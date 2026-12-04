package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 할인 주문을 만들지 못해 /apply 가 잡아 둔 한도를 푼다 (#393, POST /api/pos-plugin/coupons/release)
 *
 * @param holdId /apply 응답의 holdId
 */
public record PosPluginCouponReleaseRequest(
        @NotBlank @Size(max = 100) String merchantId,
        @NotNull @Positive Long holdId
) {}
