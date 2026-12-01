package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;

public record ExpenseBankLinkRequest(@NotNull @Positive Long bankTransactionId) {}
