package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

public record CouponManageRequest(@NotNull @Valid CouponConditionRequest condition,
                                  @NotNull @Positive Integer expectedRevision,
                                  @Size(max = 500) String reason) {}
