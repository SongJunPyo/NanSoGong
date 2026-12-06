package com.nansogong.dto;

import com.nansogong.model.PurchaseLookupType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

/**
 * 발주 제안 상품 확인 요청 (#305 · #463). 예시: contracts/purchase-suggest/lookup.request.json · search.request.json
 * LOOKUP_PRODUCT 는 payload.productId, SEARCH_PRODUCTS 는 payload.keyword (1 ~ 100자) 가 있어야 한다 (실행기 명령 payload 와 같다).
 * 조회할 쇼핑몰: supplierId(등록한 거래처) 와 mallKey(거래처로 등록하지 않은 제휴몰) 중 하나만, 둘 다 null 이면 주 거래처.
 * 둘 다 있거나 맥락에 없는 쇼핑몰이면 400
 */
public record PurchaseLookupRequest(@NotNull PurchaseLookupType type, @Positive Long supplierId, @Size(min = 1, max = 50) String mallKey,
                                    @NotNull @Valid Payload payload) {

    public record Payload(@Size(min = 1, max = 255) String productId, @Size(min = 1, max = 100) String keyword) {}
}
