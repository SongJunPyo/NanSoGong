package com.nansogong.service;

import com.nansogong.dto.IntegrationConnectionResponse;
import com.nansogong.dto.SalesCashflowResponse;
import com.nansogong.dto.SalesCashflowTransactionResponse;
import com.nansogong.model.BankAccount;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.BankAccountRepository;
import com.nansogong.repository.BankTransactionRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.function.Function;
import java.util.stream.Collectors;

/**
 * 입출금 조회 (#69, UF-17 5 · 6단계). 기준은 금융 거래일(txn_at 의 한국 시간 날짜)이다.
 * - 조회에 넣기로 한 계좌(is_included)만 센다. 해지한 계좌도 과거 거래는 넣는다
 * - 매출(POS 판매일)과 합산하지 않는다. 순입출금은 예상 이익이 아니다
 * - 받지 못한 날은 0 으로 채우지 않고 null 로 준다 (docs/rules/domain.md 입출금 조회)
 * TODO: 공용 BusinessException 이 생기면 ResponseStatusException 을 업무 예외로 바꾼다.
 */
@Service
@RequiredArgsConstructor
public class SalesCashflowService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 한 번에 조회할 수 있는 최대 일수 (1년 + 윤일) */
    static final int MAX_DAYS = 366;
    private static final BigDecimal ZERO = BigDecimal.ZERO.setScale(2);   // 금액은 DECIMAL(19,2)

    private final StoreService storeService;
    private final IntegrationService integrationService;     // 연동은 service 로만 부른다
    private final BankAccountRepository bankAccountRepository;
    private final BankTransactionRepository bankTransactionRepository;

    /** 기간 합계 · 날짜별 입출금 · 금융 연동 상태 */
    @Transactional(readOnly = true)
    public SalesCashflowResponse getCashflow(Long memberId, Long storeId, LocalDate from, LocalDate to) {
        storeService.checkOwner(memberId, storeId);
        checkRange(from, to);

        List<IntegrationConnectionResponse> connections = integrationService.getConnections(storeId, IntegrationProvider.OPEN_BANKING);
        Instant syncedUntil = syncedUntil(connections);
        LocalDate lastReceivedDate = syncedUntil == null ? null : LocalDate.ofInstant(syncedUntil, KST);
        // 받은 범위의 시작: 조회에 넣기로 한 계좌의 가장 이른 거래 날짜. 그 전은 수집 시작 전이다 (#77 리뷰)
        String first = bankTransactionRepository.findFirstKoreanDate(storeId);
        LocalDate receivedFrom = first == null ? null : LocalDate.parse(first);

        Map<LocalDate, BankTransactionRepository.DailyAmount> byDate = bankTransactionRepository
                .sumByKoreanDate(storeId, startOf(from), startOf(to.plusDays(1))).stream()
                .collect(Collectors.toMap(d -> LocalDate.parse(d.getDay()), Function.identity()));

        List<SalesCashflowResponse.Day> days = new ArrayList<>();
        BigDecimal totalIn = ZERO;
        BigDecimal totalOut = ZERO;
        boolean anyReceived = false;
        for (LocalDate date = from; !date.isAfter(to); date = date.plusDays(1)) {
            BankTransactionRepository.DailyAmount sum = byDate.get(date);
            // 거래가 들어온 날은 그대로 보여 준다. 거래가 없는 날은 받은 범위(receivedFrom ~ 마지막 동기화 날짜) 안이면 0, 밖이면 받지 못한 날(null)
            boolean received = sum != null || (receivedFrom != null && lastReceivedDate != null
                    && !date.isBefore(receivedFrom) && !date.isAfter(lastReceivedDate));
            if (!received) {
                days.add(new SalesCashflowResponse.Day(date, null, null, null));
                continue;
            }
            // DB 합계의 0 은 소수 자릿수가 없어서 금액 자릿수(DECIMAL(19,2))로 맞춘다 (0 과 0.00 이 섞여 나가지 않게)
            BigDecimal in = sum == null ? ZERO : sum.getInAmount().setScale(2);
            BigDecimal out = sum == null ? ZERO : sum.getOutAmount().setScale(2);
            days.add(new SalesCashflowResponse.Day(date, in, out, in.subtract(out)));
            totalIn = totalIn.add(in);
            totalOut = totalOut.add(out);
            anyReceived = true;
        }

        return anyReceived
                ? new SalesCashflowResponse(from, to, totalIn, totalOut, totalIn.subtract(totalOut), receivedFrom, syncedUntil, connections, days)
                : new SalesCashflowResponse(from, to, null, null, null, receivedFrom, syncedUntil, connections, days);
    }

    /** 기간의 거래 내역. 최근 거래부터 (정렬은 서버가 정한다) */
    @Transactional(readOnly = true)
    public Page<SalesCashflowTransactionResponse> getTransactions(Long memberId, Long storeId, LocalDate from, LocalDate to,
                                                                  Pageable pageable) {
        storeService.checkOwner(memberId, storeId);
        checkRange(from, to);

        Map<Long, BankAccount> accounts = bankAccountRepository.findByStoreIdAndIncludedTrue(storeId).stream()
                .collect(Collectors.toMap(BankAccount::getId, Function.identity()));
        if (accounts.isEmpty()) {
            return Page.empty(pageable);
        }
        PageRequest request = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(),
                Sort.by(Sort.Direction.DESC, "txnAt").and(Sort.by(Sort.Direction.DESC, "id")));
        return bankTransactionRepository
                .findByStoreIdAndBankAccountIdInAndTxnAtGreaterThanEqualAndTxnAtLessThan(
                        storeId, accounts.keySet(), startOf(from), startOf(to.plusDays(1)), request)
                .map(txn -> SalesCashflowTransactionResponse.from(txn, accounts.get(txn.getBankAccountId()), KST));
    }

    /**
     * 이 시각까지의 거래를 받았다고 보는 기준.
     * - 연결이 살아 있는(해제하지 않은) 연동이 있으면 그중 가장 이른 마지막 동기화 시각. 하나라도 한 번도 받지 않았으면 null
     * - 모두 해제했으면 마지막으로 받은 시각 (그 뒤로는 받지 않는다)
     * - 금융 연동이 없으면 null
     */
    private Instant syncedUntil(List<IntegrationConnectionResponse> connections) {
        List<IntegrationConnectionResponse> active = connections.stream()
                .filter(c -> c.status() != IntegrationStatus.DISCONNECTED)
                .toList();
        if (!active.isEmpty()) {
            if (active.stream().anyMatch(c -> c.lastSyncedAt() == null)) {
                return null;
            }
            return active.stream().map(IntegrationConnectionResponse::lastSyncedAt).min(Comparator.naturalOrder()).orElseThrow();
        }
        return connections.stream().map(IntegrationConnectionResponse::lastSyncedAt)
                .filter(Objects::nonNull).max(Comparator.naturalOrder()).orElse(null);
    }

    private void checkRange(LocalDate from, LocalDate to) {
        if (from.isAfter(to)) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "시작일이 종료일보다 늦습니다");
        }
        if (ChronoUnit.DAYS.between(from, to) + 1 > MAX_DAYS) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "조회 기간은 " + MAX_DAYS + "일까지입니다");
        }
    }

    /** 한국 시간 그날 00:00 */
    private static Instant startOf(LocalDate date) {
        return date.atStartOfDay(KST).toInstant();
    }
}
