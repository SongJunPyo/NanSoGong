package com.nansogong.service;

import com.nansogong.exception.ExpenseException;
import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.BankTransactionCategory;
import com.nansogong.model.BankTransactionDirection;
import com.nansogong.repository.ExpenseBankRepository;
import com.nansogong.repository.ExpenseBankRepository.BankRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;

import java.time.*;
import java.util.*;
import com.nansogong.dto.ExpenseBankTransactionResponse;

/** 비용 관리 전용 은행 거래 계약. ExpenseService가 권한 및 store 잠금을 확인한 트랜잭션에서만 부른다. */
@Service
@RequiredArgsConstructor
@Transactional(propagation = Propagation.MANDATORY)
public class ExpenseBankService {
    private final ExpenseBankRepository banks;
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    BankRecord require(Long storeId, Long bankId, boolean lock) {
        BankRecord bank = banks.find(storeId, bankId, lock).orElseThrow(() -> new ExpenseException(
                HttpStatus.NOT_FOUND, "EXPENSE_BANK_TRANSACTION_NOT_FOUND", "비용에 연결할 출금 거래를 찾을 수 없어요"));
        if (bank.direction() != BankTransactionDirection.OUT) throw new ExpenseException(HttpStatus.BAD_REQUEST,
                "EXPENSE_OUTGOING_REQUIRED", "출금 거래만 비용에 연결할 수 있어요");
        return bank;
    }

    void ensureOperatingCost(BankRecord bank) {
        if (bank.purchaseOrderId() != null || bank.category() == BankTransactionCategory.SUPPLIER_PAYMENT) {
            throw new ExpenseException(HttpStatus.BAD_REQUEST, "EXPENSE_SUPPLIER_PAYMENT_EXCLUDED",
                    "재료 구매 대금은 입출금에서 확인해 주세요. 운영 비용으로 다시 차감하지 않아요");
        }
    }

    void confirm(Long storeId, BankRecord bank, ExpenseCategory category) {
        ensureOperatingCost(bank);
        banks.classify(storeId, bank.id(), BankTransactionCategory.valueOf(category.name()));
    }

    void classify(Long storeId, BankRecord bank, BankTransactionCategory category) {
        if (bank.purchaseOrderId() != null && category != BankTransactionCategory.SUPPLIER_PAYMENT) {
            throw new ExpenseException(HttpStatus.BAD_REQUEST, "EXPENSE_SUPPLIER_PAYMENT_EXCLUDED", "발주에 연결된 재료 구매 대금은 운영 비용으로 분류할 수 없어요");
        }
        banks.classify(storeId, bank.id(), category);
    }

    Map<Long, LocalDate> dates(Long storeId, Collection<Long> ids) { return banks.dates(storeId, ids); }

    Page<ExpenseBankTransactionResponse> list(Long storeId, LocalDate from, LocalDate to, Pageable page) {
        Instant start = from.atStartOfDay(KST).toInstant();
        Instant end = to.plusDays(1).atStartOfDay(KST).toInstant();
        return new PageImpl<>(banks.list(storeId, start, end, page.getPageSize(), page.getOffset()).stream()
                .map(BankRecord::response).toList(), page, banks.count(storeId, start, end));
    }
}
