package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.*;
import java.util.List;

public record ExpensePayrollSplitRequest(@NotNull @Size(min = 2, max = 100) List<@NotNull @Valid Part> parts) {
    public record Part(@NotNull @Positive Long bankTransactionId, @Size(max = 255) String memo) {}
}
