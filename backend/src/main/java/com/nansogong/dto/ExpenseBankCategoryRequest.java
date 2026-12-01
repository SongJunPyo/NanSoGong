package com.nansogong.dto;

import com.nansogong.model.BankTransactionCategory;
import jakarta.validation.constraints.NotNull;

public record ExpenseBankCategoryRequest(@NotNull BankTransactionCategory category) {}
