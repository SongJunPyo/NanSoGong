package com.nansogong.dto;

import com.nansogong.model.ExpenseConfirmationStatus;
import jakarta.validation.constraints.NotNull;

public record ExpenseConfirmationRequest(@NotNull ExpenseConfirmationStatus status) {}
