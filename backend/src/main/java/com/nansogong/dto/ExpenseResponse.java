package com.nansogong.dto;

import com.nansogong.model.*;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

public record ExpenseResponse(Long expenseId, Long storeId, ExpenseCategory category, BigDecimal amount,
        LocalDate periodStart, LocalDate periodEnd, ExpenseAllocation allocation, ExpenseSource source,
        ExpenseStatus status, Long bankTransactionId, LocalDate bankDate, String memo,
        Long duplicateOfExpenseId, Long replacesExpenseId, Instant createdAt, Instant updatedAt) {
    public static ExpenseResponse from(Expense expense, LocalDate bankDate) {
        return new ExpenseResponse(expense.getId(), expense.getStoreId(), expense.getCategory(), expense.getAmount(),
                expense.getPeriodStart(), expense.getPeriodEnd(), expense.getAllocation(), expense.getSource(),
                expense.getStatus(), expense.getBankTransactionId(), bankDate, expense.getMemo(),
                expense.getDuplicateOfExpenseId(), expense.getReplacesExpenseId(), expense.getCreatedAt(), expense.getUpdatedAt());
    }
}
