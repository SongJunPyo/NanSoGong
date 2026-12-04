package com.nansogong.dto;

import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;

/**
 * 플러그인이 쿠폰 할인 주문을 만든 뒤 보내는 사용 기록 (#393, POST /api/pos-plugin/coupons/use).
 * 할인액은 받지 않는다: 서버가 /apply 때 잡아 둔 값(holdId)으로 기록한다
 *
 * @param holdId      /apply 응답의 holdId
 * @param orderId     플러그인 order.add 가 돌려준 토스 주문 ID. 같은 주문은 한 번만 기록한다
 * @param orderAmount 할인 뒤 결제할 금액 (원, 정수)
 */
public record PosPluginCouponUseRequest(
        @NotBlank @Size(max = 100) String merchantId,
        @NotNull @Positive Long couponId,
        @NotNull @Positive Long holdId,
        @NotBlank @Size(max = 80) String orderId,
        @NotNull @PositiveOrZero @Digits(integer = 12, fraction = 0) BigDecimal orderAmount
) {}
