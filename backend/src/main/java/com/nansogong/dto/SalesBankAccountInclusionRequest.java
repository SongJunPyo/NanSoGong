package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;

public record SalesBankAccountInclusionRequest(@NotNull Boolean included) {}
