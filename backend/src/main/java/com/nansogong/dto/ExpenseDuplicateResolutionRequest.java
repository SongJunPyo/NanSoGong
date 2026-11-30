package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record ExpenseDuplicateResolutionRequest(@NotNull Decision decision, @Positive Long targetExpenseId) {
    public enum Decision { SAME, SEPARATE }
}
