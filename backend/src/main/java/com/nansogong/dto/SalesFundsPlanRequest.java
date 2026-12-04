package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/** 계산용 입력이다. 은행 잔액·거래·비용 원본을 변경하지 않는다. */
public record SalesFundsPlanRequest(
        @Min(7) @Max(30) Integer days,
        @Digits(integer = 17, fraction = 2) BigDecimal openingBalance,
        @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal operatingMinimum,
        @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal reservePercentage,
        @Min(0) @Max(14) Integer depositDelayDays,
        @DecimalMin("0") @DecimalMax("100") @Digits(integer = 3, fraction = 2) BigDecimal receiptPercentage,
        @Size(max = 100) List<@NotNull @Valid ExpenseDate> expenseDates,
        @Size(max = 50) List<@NotNull @Valid AdditionalExpense> additionalExpenses) {
    public SalesFundsPlanRequest {
        days = days == null ? 7 : days;
        operatingMinimum = operatingMinimum == null ? BigDecimal.ZERO : operatingMinimum;
        expenseDates = expenseDates == null ? List.of() : expenseDates;
        additionalExpenses = additionalExpenses == null ? List.of() : additionalExpenses;
    }

    @AssertTrue(message = "7일 또는 30일을 선택하고 예상 매출의 입금 비율을 함께 입력해 주세요")
    public boolean isValidPlan() {
        return (days == 7 || days == 30) && (depositDelayDays == null) == (receiptPercentage == null);
    }

    public record ExpenseDate(@NotNull @Positive Long expenseId, @NotNull LocalDate paymentDate) {}
    public record AdditionalExpense(@NotBlank @Size(max = 60) String label, @NotNull LocalDate date,
            @NotNull @Positive @Digits(integer = 17, fraction = 2) BigDecimal amount) {}
}
