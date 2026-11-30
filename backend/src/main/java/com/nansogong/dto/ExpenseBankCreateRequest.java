package com.nansogong.dto;

import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;
import java.time.LocalDate;

/** 기간 3개를 모두 생략하면 은행 출금일 하루 + ON_DATE. 금액은 은행 거래에서 읽는다. */
public record ExpenseBankCreateRequest(@NotNull ExpenseCategory category, LocalDate periodStart,
        LocalDate periodEnd, ExpenseAllocation allocation, @Size(max = 255) String memo) {}
