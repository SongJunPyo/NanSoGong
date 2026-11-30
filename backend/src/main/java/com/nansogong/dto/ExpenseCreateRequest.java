package com.nansogong.dto;

import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;

public record ExpenseCreateRequest(@NotNull ExpenseCategory category,
        @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal amount,
        @NotNull LocalDate periodStart, @NotNull LocalDate periodEnd,
        @NotNull ExpenseAllocation allocation, @Size(max = 255) String memo) {}
