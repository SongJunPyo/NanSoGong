package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 토스 POS 플러그인이 보내는 장바구니 (#393, POST /api/pos-plugin/coupons/applicable · /apply). 예시: contracts/pos-plugin/README.md
 *
 * @param merchantId 플러그인 getMerchant().id (토스 가맹점 ID). 연결된 토스 연동으로 매장을 찾는다
 * @param couponId   /apply 에서 직원이 고른 쿠폰. /applicable 에서는 보내지 않는다
 */
public record PosPluginCartRequest(
        @NotBlank @Size(max = 100) String merchantId,
        @NotNull @Size(max = 100) List<@NotNull @Valid Line> lines,
        @Positive Long couponId
) {
    /**
     * 장바구니 한 줄
     *
     * @param itemId    토스 상품 ID (POS 메뉴 연결의 POS 메뉴 코드)
     * @param unitPrice 메뉴 1개 가격(원, 옵션 가격 빼고). 할인은 옵션에 붙이지 않는다
     */
    public record Line(
            @NotBlank @Size(max = 100) String itemId,
            @Size(max = 100) String title,
            @NotNull @Min(1) @Max(999) Integer quantity,
            @NotNull @PositiveOrZero Long unitPrice
    ) {}
}
