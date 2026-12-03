package com.nansogong.dto;

import com.nansogong.model.PurchaseLookupType;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 발주 제안 상품 확인 요청 (#305). 예시: contracts/purchase-suggest/lookup.request.json · search.request.json
 * LOOKUP_PRODUCT 는 payload.productId, SEARCH_PRODUCTS 는 payload.keyword (1 ~ 100자) 가 있어야 한다 (실행기 명령 payload 와 같다).
 */
public record PurchaseLookupRequest(@NotNull PurchaseLookupType type, @NotNull @Valid Payload payload) {

    public record Payload(@Size(min = 1, max = 255) String productId, @Size(min = 1, max = 100) String keyword) {}
}
