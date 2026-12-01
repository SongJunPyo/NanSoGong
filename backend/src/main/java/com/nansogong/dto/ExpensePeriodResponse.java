package com.nansogong.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 5-2·5-4 공용 조회 계약. 원본 금액/기간/배분 방식만 제공하고 원가율·예상 이익은 계산하지 않는다. */
public record ExpensePeriodResponse(Long storeId, LocalDate from, LocalDate to, Instant fetchedAt,
        List<ExpenseResponse> expenses, List<ExpenseConfirmationResponse> confirmations,
        List<ExpenseConfirmationResponse> unconfirmed) {}
