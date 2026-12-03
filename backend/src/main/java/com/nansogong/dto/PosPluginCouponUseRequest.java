package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 플러그인이 쿠폰 할인 주문을 만든 뒤 보내는 사용 기록 (#393, POST /api/pos-plugin/coupons/use)
 *
 * @param orderId        플러그인 order.add 가 돌려준 토스 주문 ID. 같은 주문은 한 번만 기록한다
 * @param discountAmount 주문에 붙인 쿠폰 할인액 (원, /apply 가 준 값)
 * @param orderAmount    할인 뒤 결제할 금액 (원)
 */
public record PosPluginCouponUseRequest(
        @NotBlank @Size(max = 100) String merchantId,
        @NotNull @Positive Long couponId,
        @NotBlank @Size(max = 80) String orderId,
        @NotNull @Positive Long discountAmount,
        @NotNull @PositiveOrZero Long orderAmount
) {}
