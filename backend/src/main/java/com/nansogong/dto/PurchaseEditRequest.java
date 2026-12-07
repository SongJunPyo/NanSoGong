package com.nansogong.dto;

import com.nansogong.model.PurchaseEditReason;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 발주 추천안 직접 수정 (POST …/purchase-orders/suggestions/{suggestionId}/edits, #400 · #463).
 * 남길 후보와 수량만 보낸다: 보내지 않은 후보는 뺀다. 상품 · 쇼핑몰은 바꿀 수 없다 (다시 조회해야 해서 재생성으로).
 * @param reasonText 이유 설명 (OTHER 면 필수)
 */
public record PurchaseEditRequest(@NotEmpty @Size(max = 10) List<@NotNull @Valid Line> candidates,
                                  @NotNull PurchaseEditReason reason,
                                  @Size(max = 400) String reasonText) {

    /** @param qty 주문할 상품 개수 (1 이상 정수) */
    public record Line(@NotBlank @Size(max = 20) String candidateId, @NotNull @Positive @Max(100_000) Integer qty) {}
}
