package com.nansogong.dto;

import com.nansogong.model.*;
import java.time.Instant;
import java.time.LocalDate;

public record ExpenseConfirmationResponse(LocalDate month, ExpenseCategory category,
        ExpenseConfirmationStatus status, Long confirmedBy, Instant confirmedAt) {
    public static ExpenseConfirmationResponse from(ExpenseConfirmation value) {
        return new ExpenseConfirmationResponse(value.getMonth(), value.getCategory(), value.getStatus(),
                value.getConfirmedBy(), value.getConfirmedAt());
    }
    public static ExpenseConfirmationResponse unconfirmed(LocalDate month, ExpenseCategory category) {
        return new ExpenseConfirmationResponse(month, category, ExpenseConfirmationStatus.UNCONFIRMED, null, null);
    }
}
