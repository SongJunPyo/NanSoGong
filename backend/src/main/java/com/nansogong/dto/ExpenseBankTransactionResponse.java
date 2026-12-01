package com.nansogong.dto;

import com.nansogong.model.BankTransactionCategory;
import com.nansogong.model.BankTransactionCategorySource;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/** 계좌 번호·인증 참조 없이 비용 확인에 필요한 은행 거래만 제공한다. */
public record ExpenseBankTransactionResponse(Long bankTransactionId, LocalDate date, Instant transactionAt,
        String timePrecision, BigDecimal amount, String description, BankTransactionCategory category, BankTransactionCategorySource categorySource,
        Long linkedExpenseId) {}
