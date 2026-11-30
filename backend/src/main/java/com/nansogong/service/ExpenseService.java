package com.nansogong.service;

import com.nansogong.dto.*;
import com.nansogong.exception.ExpenseException;
import com.nansogong.model.*;
import com.nansogong.repository.ExpenseRepository;
import com.nansogong.repository.ExpenseConfirmationRepository;
import com.nansogong.repository.ExpenseBankRepository.BankRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;

/**
 * 5-3 비용 등록·관리. 금액 원본과 기간을 제공하며 원가율·예상 이익 계산은 5-4/5-5가 담당한다.
 * 모든 변경·확인은 store 단위 advisory lock을 먼저 잡아 신규 생성과 '해당 없음' 확인도 직렬화한다.
 */
@Service
@RequiredArgsConstructor
public class ExpenseService {
    private final StoreService stores;
    private final ExpenseRepository expenses;
    private final ExpenseConfirmationRepository confirmations;
    private final ExpenseBankService banks;

    @Transactional
    public ExpenseWriteResult create(Long memberId, Long storeId, String requestKey, ExpenseCreateRequest request) {
        beginWrite(memberId, storeId);
        validate(request);
        String hash = fingerprint("MANUAL", null, request);
        Expense replay = replay(storeId, requestKey, hash);
        if (replay != null) return new ExpenseWriteResult(response(replay), false);
        Expense value = Expense.create(storeId, request.category(), money(request.amount()), request.periodStart(), request.periodEnd(),
                request.allocation(), memo(request.memo()), ExpenseSource.MANUAL, null, requestKey, hash);
        markCandidate(value);
        expenses.saveAndFlush(value);
        invalidate(value);
        return new ExpenseWriteResult(response(value), true);
    }

    @Transactional
    public ExpenseResponse update(Long memberId, Long storeId, Long expenseId, ExpenseCreateRequest request) {
        beginWrite(memberId, storeId);
        validate(request);
        Expense value = require(storeId, expenseId);
        ensureEditable(value);
        if (sameFields(value, request)) return response(value);
        boolean duplicateCriteriaChanged = !sameDuplicateCriteria(value, request);
        if (value.getBankTransactionId() != null) {
            BankRecord bank = banks.require(storeId, value.getBankTransactionId(), true);
            sameAmount(bank, request.amount());
            banks.confirm(storeId, bank, request.category());
        }
        invalidate(value);
        value.update(request.category(), money(request.amount()), request.periodStart(), request.periodEnd(), request.allocation(), memo(request.memo()));
        if (duplicateCriteriaChanged && value.getStatus() != ExpenseStatus.EXCLUDED) markCandidate(value);
        expenses.flush();
        invalidate(value);
        return response(value);
    }

    @Transactional(readOnly = true)
    public ExpenseResponse get(Long memberId, Long storeId, Long expenseId) {
        stores.checkOwner(memberId, storeId);
        return response(require(storeId, expenseId));
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<ExpenseResponse> list(Long memberId, Long storeId, LocalDate from, LocalDate to,
                                      ExpenseCategory category, ExpenseStatus status, Pageable pageable) {
        stores.checkOwner(memberId, storeId);
        queryRange(from, to);
        Page<Expense> page = expenses.findPeriod(storeId, from, to, category, status, page(pageable));
        Map<Long, LocalDate> dates = bankDates(storeId, page.getContent());
        return page.map(e -> ExpenseResponse.from(e, bankDate(e, dates)));
    }

    /** 다른 도메인도 이 메서드로만 비용 원본/확인을 읽는다. 같은 조회의 확인 상태와 금액은 같은 DB 스냅샷이다. */
    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public ExpensePeriodResponse getPeriod(Long memberId, Long storeId, LocalDate from, LocalDate to) {
        stores.checkOwner(memberId, storeId);
        queryRange(from, to);
        List<Expense> values = expenses.findAppliedPeriod(storeId, from, to);
        Map<Long, LocalDate> dates = bankDates(storeId, values);
        List<ExpenseConfirmationResponse> checks = readConfirmations(storeId, from.withDayOfMonth(1), to.withDayOfMonth(1));
        return new ExpensePeriodResponse(storeId, from, to, Instant.now(),
                values.stream().map(e -> ExpenseResponse.from(e, bankDate(e, dates))).toList(), checks,
                checks.stream().filter(c -> c.status() == ExpenseConfirmationStatus.UNCONFIRMED).toList());
    }

    @Transactional(readOnly = true)
    public Page<ExpenseResponse> duplicateCandidates(Long memberId, Long storeId, Long expenseId, Pageable pageable) {
        stores.checkOwner(memberId, storeId);
        List<Expense> values = duplicates(require(storeId, expenseId));
        Pageable page = page(pageable);
        List<Expense> content = values.stream().skip(page.getOffset()).limit(page.getPageSize()).toList();
        Map<Long, LocalDate> dates = bankDates(storeId, content);
        return new PageImpl<>(content.stream().map(e -> ExpenseResponse.from(e, bankDate(e, dates))).toList(), page, values.size());
    }

    @Transactional
    public ExpenseResponse changeStatus(Long memberId, Long storeId, Long expenseId, ExpenseStatusRequest request) {
        beginWrite(memberId, storeId);
        if (request.status() == null || request.status() == ExpenseStatus.DUPLICATE_CANDIDATE) throw invalid("반영 또는 제외를 선택해 주세요");
        Expense value = require(storeId, expenseId);
        ensureEditable(value);
        if (value.getStatus() == request.status()) return response(value);
        if (request.status() == ExpenseStatus.APPLIED && value.getBankTransactionId() != null) {
            BankRecord bank = banks.require(storeId, value.getBankTransactionId(), true);
            banks.ensureOperatingCost(bank);
            if (bank.category() != BankTransactionCategory.valueOf(value.getCategory().name())) throw conflict("EXPENSE_BANK_CATEGORY_CONFLICT", "출금 거래와 비용의 분류를 먼저 확인해 주세요");
            sameAmount(bank, value.getAmount());
        }
        // 재반영은 중복 검사를 거친다. 후보를 별개 비용으로 확정하는 것은 SEPARATE만 담당한다.
        if (request.status() == ExpenseStatus.APPLIED) markCandidate(value);
        else value.changeStatus(ExpenseStatus.EXCLUDED);
        invalidate(value);
        return response(value);
    }

    @Transactional
    public ExpenseWriteResult createFromBank(Long memberId, Long storeId, Long bankId, String requestKey, ExpenseBankCreateRequest request) {
        beginWrite(memberId, storeId);
        BankRecord bank = banks.require(storeId, bankId, true);
        ExpenseCreateRequest input = bankInput(bank, request);
        validate(input);
        String hash = fingerprint("BANK", bankId, input);
        Expense replay = replay(storeId, requestKey, hash);
        if (replay != null) return new ExpenseWriteResult(response(replay), false);
        banks.ensureOperatingCost(bank);
        Optional<Expense> linked = expenses.findByStoreIdAndBankTransactionId(storeId, bankId);
        if (linked.isPresent()) {
            throw conflict("EXPENSE_BANK_ALREADY_LINKED", "이미 비용에 연결된 출금이에요. 기존 비용을 확인해 주세요");
        }
        banks.confirm(storeId, bank, request.category());
        Expense value = Expense.create(storeId, input.category(), bank.amount(), input.periodStart(), input.periodEnd(), input.allocation(),
                memo(input.memo()), ExpenseSource.BANK, bankId, requestKey, hash);
        markCandidate(value);
        expenses.saveAndFlush(value);
        invalidate(value);
        return new ExpenseWriteResult(response(value), true);
    }

    @Transactional
    public ExpenseResponse linkBank(Long memberId, Long storeId, Long expenseId, ExpenseBankLinkRequest request) {
        beginWrite(memberId, storeId);
        Expense value = require(storeId, expenseId);
        ensureEditable(value);
        BankRecord bank = banks.require(storeId, request.bankTransactionId(), true);
        banks.ensureOperatingCost(bank);
        sameAmount(bank, value.getAmount());
        if (value.getBankTransactionId() != null) {
            if (value.getBankTransactionId().equals(bank.id())) return response(value);
            throw conflict("EXPENSE_BANK_ALREADY_LINKED", "이미 다른 출금에 연결된 비용이에요");
        }
        if (expenses.findByStoreIdAndBankTransactionId(storeId, bank.id()).isPresent()) {
            throw conflict("EXPENSE_BANK_ALREADY_LINKED", "이미 다른 비용에 연결된 출금이에요. 중복 후보에서 같은 비용으로 확인해 주세요");
        }
        banks.confirm(storeId, bank, value.getCategory());
        value.linkBank(bank.id());
        // 출금 연결은 근거만 보완한다. 금액·분류·적용 기간이 같으면 기존 반영 결정을 유지한다.
        invalidate(value);
        return response(value);
    }

    @Transactional
    public ExpenseBankTransactionResponse classifyBank(Long memberId, Long storeId, Long bankId, ExpenseBankCategoryRequest request) {
        beginWrite(memberId, storeId);
        BankRecord bank = banks.require(storeId, bankId, true);
        BankTransactionCategory category = request.category();
        if (category == null || category == BankTransactionCategory.SETTLEMENT || category == BankTransactionCategory.NEEDS_CHECK) {
            throw invalid("출금의 비용 분류 또는 재료 구매 대금을 선택해 주세요");
        }
        if (bank.category() == category && bank.categorySource() == BankTransactionCategorySource.OWNER) return bank.response();
        Optional<Expense> linked = expenses.findByStoreIdAndBankTransactionId(storeId, bankId);
        if (linked.isPresent()) {
            Expense value = linked.get();
            invalidate(value);
            if (category == BankTransactionCategory.SUPPLIER_PAYMENT) value.changeStatus(ExpenseStatus.EXCLUDED);
            else {
                ExpenseCategory nextCategory = ExpenseCategory.valueOf(category.name());
                boolean categoryChanged = value.getCategory() != nextCategory;
                value.reclassify(nextCategory);
                if (categoryChanged && value.getStatus() != ExpenseStatus.EXCLUDED) markCandidate(value);
            }
            invalidate(value);
        }
        banks.classify(storeId, bank, category);
        return banks.require(storeId, bankId, false).response();
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public Page<ExpenseBankTransactionResponse> bankTransactions(Long memberId, Long storeId, LocalDate from, LocalDate to, Pageable pageable) {
        stores.checkOwner(memberId, storeId);
        queryRange(from, to);
        return banks.list(storeId, from, to, page(pageable));
    }

    @Transactional
    public ExpenseResponse resolveDuplicate(Long memberId, Long storeId, Long expenseId, ExpenseDuplicateResolutionRequest request) {
        beginWrite(memberId, storeId);
        Expense value = require(storeId, expenseId);
        if (request.decision() == ExpenseDuplicateResolutionRequest.Decision.SEPARATE) {
            if (request.targetExpenseId() != null) throw invalid("별개 비용 확인에는 연결 대상이 필요하지 않아요");
            ensureEditable(value);
            if (value.getStatus() == ExpenseStatus.APPLIED) return response(value);
            if (value.getStatus() != ExpenseStatus.DUPLICATE_CANDIDATE) throw conflict("EXPENSE_NOT_CANDIDATE", "확인할 중복 후보가 아니에요");
            value.changeStatus(ExpenseStatus.APPLIED);
            invalidate(value);
            return response(value);
        }
        if (request.decision() == null || request.targetExpenseId() == null || expenseId.equals(request.targetExpenseId())) throw invalid("같은 비용으로 연결할 대상을 선택해 주세요");
        if (value.getDuplicateOfExpenseId() != null) {
            if (!value.getDuplicateOfExpenseId().equals(request.targetExpenseId())) throw conflict("EXPENSE_ALREADY_MERGED", "이미 다른 비용으로 연결한 항목이에요");
            return response(require(storeId, value.getDuplicateOfExpenseId()));
        }
        if (value.getStatus() != ExpenseStatus.DUPLICATE_CANDIDATE) throw conflict("EXPENSE_NOT_CANDIDATE", "확인할 중복 후보가 아니에요");
        Expense target = require(storeId, request.targetExpenseId());
        if (duplicates(value).stream().noneMatch(e -> e.getId().equals(target.getId()))) throw conflict("EXPENSE_DUPLICATE_MISMATCH", "금액·분류·날짜가 맞는 기존 반영 비용을 선택해 주세요");
        if (value.getBankTransactionId() != null && target.getBankTransactionId() != null
                && !value.getBankTransactionId().equals(target.getBankTransactionId())) {
            throw conflict("EXPENSE_BANK_LINK_CONFLICT", "서로 다른 두 출금을 비용 한 건에 연결할 수 없어요");
        }
        Long bankId = value.getBankTransactionId();
        invalidate(value);
        invalidate(target);
        value.releaseBank();
        value.mergeInto(target.getId());
        expenses.flush(); // UQ bank_transaction_id를 먼저 해제한 뒤 기존 비용에 옮긴다.
        if (target.getBankTransactionId() == null && bankId != null) target.linkBank(bankId);
        expenses.flush();
        return response(target);
    }

    @Transactional
    public List<ExpenseResponse> splitPayroll(Long memberId, Long storeId, Long expenseId, ExpensePayrollSplitRequest request) {
        beginWrite(memberId, storeId);
        Expense original = require(storeId, expenseId);
        if (request.parts() == null || request.parts().size() < 2 || request.parts().size() > 100
                || request.parts().stream().map(ExpensePayrollSplitRequest.Part::bankTransactionId).distinct().count() != request.parts().size()) {
            throw invalid("서로 다른 출금 거래를 2~100개 선택해 주세요");
        }
        List<Expense> previous = expenses.findByStoreIdAndReplacesExpenseIdOrderByIdAsc(storeId, expenseId);
        if (!previous.isEmpty()) {
            if (previous.size() != request.parts().size() || request.parts().stream().anyMatch(p -> previous.stream()
                    .noneMatch(e -> Objects.equals(e.getBankTransactionId(), p.bankTransactionId()) && Objects.equals(e.getMemo(), memo(p.memo()))))) {
                throw conflict("EXPENSE_PAYROLL_ALREADY_REPLACED", "이미 다른 내용으로 나눈 급여예요");
            }
            return responses(storeId, previous);
        }
        if (original.getSource() != ExpenseSource.MANUAL || original.getCategory() != ExpenseCategory.PAYROLL || original.getStatus() != ExpenseStatus.APPLIED
                || original.getBankTransactionId() != null || original.getDuplicateOfExpenseId() != null) {
            throw conflict("EXPENSE_PAYROLL_SPLIT_NOT_ALLOWED", "출금에 연결하지 않은 반영 중 급여 합계만 나눌 수 있어요");
        }
        List<BankRecord> bankRows = new ArrayList<>();
        // ID 순서로 행을 잡아 다른 비용 요청과도 잠금 순서를 일정하게 유지한다.
        for (Long id : request.parts().stream().map(ExpensePayrollSplitRequest.Part::bankTransactionId).sorted().toList()) {
            BankRecord bank = banks.require(storeId, id, true);
            banks.ensureOperatingCost(bank);
            if (expenses.findByStoreIdAndBankTransactionId(storeId, id).isPresent()) throw conflict("EXPENSE_BANK_ALREADY_LINKED", "이미 비용에 연결된 출금이 있어요");
            bankRows.add(bank);
        }
        BigDecimal total = bankRows.stream().map(BankRecord::amount).reduce(BigDecimal.ZERO, BigDecimal::add);
        if (original.getAmount().compareTo(total) != 0) throw invalid("개별 급여의 합계가 기존 급여와 같아야 해요");
        List<Expense> replacements = new ArrayList<>();
        for (BankRecord bank : bankRows) {
            String partMemo = request.parts().stream().filter(p -> p.bankTransactionId().equals(bank.id())).findFirst().orElseThrow().memo();
            banks.confirm(storeId, bank, ExpenseCategory.PAYROLL);
            Expense value = Expense.create(storeId, ExpenseCategory.PAYROLL, bank.amount(), original.getPeriodStart(), original.getPeriodEnd(),
                    original.getAllocation(), memo(partMemo), ExpenseSource.BANK, bank.id(), null, null);
            value.replace(original.getId());
            replacements.add(expenses.save(value));
        }
        original.changeStatus(ExpenseStatus.EXCLUDED);
        invalidate(original);
        expenses.flush();
        return responses(storeId, replacements);
    }

    @Transactional
    public ExpenseConfirmationResponse confirmMonth(Long memberId, Long storeId, int year, int month,
            ExpenseCategory category, ExpenseConfirmationRequest request) {
        beginWrite(memberId, storeId);
        LocalDate date = month(year, month);
        if (category == null || request.status() == null) throw invalid("비용 분류와 확인 상태를 선택해 주세요");
        if (request.status() == ExpenseConfirmationStatus.NOT_APPLICABLE && expenses
                .existsByStoreIdAndCategoryAndStatusAndAmountGreaterThanAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqual(
                        storeId, category, ExpenseStatus.APPLIED, BigDecimal.ZERO, date.plusMonths(1).minusDays(1), date)) {
            throw conflict("EXPENSE_POSITIVE_COST_EXISTS", "반영된 비용이 있어 해당 없음으로 확인할 수 없어요");
        }
        ExpenseConfirmation value = confirmations.findByStoreIdAndMonthAndCategory(storeId, date, category)
                .orElseGet(() -> ExpenseConfirmation.create(storeId, date, category));
        if (value.getStatus() != request.status()) value.confirm(request.status(), memberId);
        confirmations.saveAndFlush(value);
        return ExpenseConfirmationResponse.from(value);
    }

    @Transactional(readOnly = true)
    public List<ExpenseConfirmationResponse> confirmations(Long memberId, Long storeId, int year, int month) {
        stores.checkOwner(memberId, storeId);
        LocalDate date = month(year, month);
        return readConfirmations(storeId, date, date);
    }

    private void beginWrite(Long memberId, Long storeId) {
        stores.checkOwner(memberId, storeId);
        expenses.lockStore(storeId);
    }

    private Expense require(Long storeId, Long id) {
        return expenses.findByIdAndStoreId(id, storeId).orElseThrow(() -> new ExpenseException(HttpStatus.NOT_FOUND,
                "EXPENSE_NOT_FOUND", "비용을 찾을 수 없어요"));
    }

    private void ensureEditable(Expense value) {
        if (value.getDuplicateOfExpenseId() != null || !expenses.findByStoreIdAndReplacesExpenseIdOrderByIdAsc(value.getStoreId(), value.getId()).isEmpty()) {
            throw conflict("EXPENSE_ALREADY_REPLACED", "다른 비용으로 연결하거나 나눈 원본은 수정할 수 없어요. 반영된 비용을 수정해 주세요");
        }
    }

    private Expense replay(Long storeId, String key, String hash) {
        if (key == null || !key.matches("[A-Za-z0-9][A-Za-z0-9._:-]{0,99}")) throw invalid("Idempotency-Key를 1~100자의 영문·숫자·._:-로 넣어 주세요");
        Expense value = expenses.findByStoreIdAndRequestKey(storeId, key).orElse(null);
        if (value != null && !hash.equals(value.getRequestHash())) throw conflict("EXPENSE_REQUEST_KEY_REUSED", "같은 요청 키로 다른 비용을 저장할 수 없어요");
        return value;
    }

    private void markCandidate(Expense value) {
        value.changeStatus(duplicates(value).isEmpty() ? ExpenseStatus.APPLIED : ExpenseStatus.DUPLICATE_CANDIDATE);
    }

    private List<Expense> duplicates(Expense value) {
        List<Expense> possible = expenses.findPossibleDuplicates(value.getStoreId(), value.getCategory(), value.getAmount(), value.getId() == null ? -1L : value.getId());
        List<Expense> all = new ArrayList<>(possible); all.add(value);
        Map<Long, LocalDate> dates = bankDates(value.getStoreId(), all);
        LocalDate bankDay = bankDate(value, dates);
        return possible.stream().filter(other -> {
            if (bankDay != null) return matchesDate(other, bankDay);
            LocalDate otherDay = bankDate(other, dates);
            if (otherDay != null) return matchesDate(value, otherDay);
            return value.getPeriodStart().equals(other.getPeriodStart()) && value.getPeriodEnd().equals(other.getPeriodEnd())
                    && value.getAllocation() == other.getAllocation();
        }).toList();
    }

    private boolean matchesDate(Expense value, LocalDate bankDay) {
        int window = value.getAllocation() == ExpenseAllocation.ON_DATE ? 3 : 7;
        return !bankDay.isBefore(value.getPeriodStart().minusDays(window)) && !bankDay.isAfter(value.getPeriodEnd().plusDays(window));
    }

    private void invalidate(Expense value) {
        confirmations.invalidate(value.getStoreId(), value.getCategory(), value.getPeriodStart().withDayOfMonth(1), value.getPeriodEnd().withDayOfMonth(1));
    }

    private List<ExpenseConfirmationResponse> readConfirmations(Long storeId, LocalDate first, LocalDate last) {
        Map<String, ExpenseConfirmation> existing = new HashMap<>();
        confirmations.findByStoreIdAndMonthBetween(storeId, first, last).forEach(c -> existing.put(c.getMonth() + ":" + c.getCategory(), c));
        List<ExpenseConfirmationResponse> result = new ArrayList<>();
        for (LocalDate date = first; !date.isAfter(last); date = date.plusMonths(1)) {
            for (ExpenseCategory category : ExpenseCategory.values()) {
                ExpenseConfirmation value = existing.get(date + ":" + category);
                result.add(value == null ? ExpenseConfirmationResponse.unconfirmed(date, category) : ExpenseConfirmationResponse.from(value));
            }
        }
        return List.copyOf(result);
    }

    private LocalDate bankDate(Expense value, Map<Long, LocalDate> dates) {
        return value.getBankTransactionId() == null ? null : dates.get(value.getBankTransactionId());
    }
    private ExpenseResponse response(Expense value) {
        return ExpenseResponse.from(value, value.getBankTransactionId() == null ? null : banks.dates(value.getStoreId(), List.of(value.getBankTransactionId())).get(value.getBankTransactionId()));
    }
    private List<ExpenseResponse> responses(Long storeId, List<Expense> values) {
        Map<Long, LocalDate> dates = bankDates(storeId, values);
        return values.stream().map(e -> ExpenseResponse.from(e, bankDate(e, dates))).toList();
    }
    private Map<Long, LocalDate> bankDates(Long storeId, Collection<Expense> values) {
        return banks.dates(storeId, values.stream().map(Expense::getBankTransactionId).filter(Objects::nonNull).distinct().toList());
    }
    private boolean sameFields(Expense value, ExpenseCreateRequest request) {
        return sameDuplicateCriteria(value, request) && Objects.equals(value.getMemo(), memo(request.memo()));
    }
    private boolean sameDuplicateCriteria(Expense value, ExpenseCreateRequest request) {
        return value.getCategory() == request.category() && value.getAmount().compareTo(request.amount()) == 0
                && value.getPeriodStart().equals(request.periodStart()) && value.getPeriodEnd().equals(request.periodEnd())
                && value.getAllocation() == request.allocation();
    }
    private ExpenseCreateRequest bankInput(BankRecord bank, ExpenseBankCreateRequest request) {
        boolean defaults = request.periodStart() == null && request.periodEnd() == null && request.allocation() == null;
        return new ExpenseCreateRequest(request.category(), bank.amount(), defaults ? bank.date() : request.periodStart(),
                defaults ? bank.date() : request.periodEnd(), defaults ? ExpenseAllocation.ON_DATE : request.allocation(), request.memo());
    }
    private void sameAmount(BankRecord bank, BigDecimal amount) {
        if (bank.amount().compareTo(amount) != 0) throw invalid("비용 금액과 출금 금액이 같아야 해요");
    }
    private void validate(ExpenseCreateRequest request) {
        if (request.category() == null || request.amount() == null || request.allocation() == null) throw invalid("분류·금액·배분 방식을 입력해 주세요");
        if (request.amount().signum() < 0 || request.amount().stripTrailingZeros().scale() > 2
                || request.amount().compareTo(new BigDecimal("99999999999999999.99")) > 0) throw invalid("금액을 0 이상, 소수 둘째 자리까지 입력해 주세요");
        validDate(request.periodStart()); validDate(request.periodEnd());
        if (request.periodStart().isAfter(request.periodEnd())) throw invalid("적용 시작일이 종료일보다 늦어요");
        if (request.allocation() == ExpenseAllocation.ON_DATE && !request.periodStart().equals(request.periodEnd())) throw invalid("발생일 반영은 같은 날짜 하루로 입력해 주세요");
        if (request.memo() != null && request.memo().length() > 255) throw invalid("메모는 255자까지 입력할 수 있어요");
    }
    private void queryRange(LocalDate from, LocalDate to) {
        validDate(from); validDate(to);
        if (from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= 366) throw invalid("조회 기간은 시작일과 종료일을 포함해 366일까지 입력해 주세요");
    }
    private void validDate(LocalDate date) { if (date == null || date.getYear() < 1 || date.getYear() > 9999) throw invalid("날짜는 0001~9999년의 YYYY-MM-DD로 입력해 주세요"); }
    private LocalDate month(int year, int month) {
        if (year < 1 || year > 9999 || month < 1 || month > 12) throw invalid("기준 연도와 월을 확인해 주세요");
        return LocalDate.of(year, month, 1);
    }
    private Pageable page(Pageable page) {
        if (page.getPageNumber() < 0 || page.getPageSize() < 1) throw invalid("페이지를 확인해 주세요");
        return PageRequest.of(page.getPageNumber(), Math.min(page.getPageSize(), 100), Sort.by(Sort.Direction.DESC, "periodStart", "id"));
    }
    private BigDecimal money(BigDecimal amount) { return amount.setScale(2, RoundingMode.UNNECESSARY); }
    private String memo(String value) { return value == null || value.isBlank() ? null : value.strip(); }
    private String fingerprint(String source, Long bankId, ExpenseCreateRequest request) {
        String input = String.join("|", source, String.valueOf(bankId), request.category().name(), request.amount().stripTrailingZeros().toPlainString(),
                request.periodStart().toString(), request.periodEnd().toString(), request.allocation().name(),
                Base64.getEncoder().encodeToString(Objects.toString(memo(request.memo()), "").getBytes(StandardCharsets.UTF_8)));
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(input.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException exception) { throw new IllegalStateException("SHA-256 is required", exception); }
    }
    private ExpenseException invalid(String message) { return new ExpenseException(HttpStatus.BAD_REQUEST, "EXPENSE_INVALID_REQUEST", message); }
    private ExpenseException conflict(String code, String message) { return new ExpenseException(HttpStatus.CONFLICT, code, message); }
}
