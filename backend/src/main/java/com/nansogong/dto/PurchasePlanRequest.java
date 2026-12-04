package com.nansogong.dto;

import com.nansogong.model.PurchaseAlternativeReason;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * Python 이 만든 발주 계획 = 검증 요청 (#305). 예시: contracts/purchase-suggest/validate.request.json
 * 형식이 틀리면 400, 내용이 틀린 것은 200 + issues (AI 가 고칠 수 있게). 금액 · 수량은 숫자 · 숫자 글자 모두 받는다.
 */
public record PurchasePlanRequest(@NotNull @Positive Long supplierId, @NotEmpty @Size(max = 100) List<@NotNull @Valid Line> items) {

    /**
     * 고른 상품 한 줄 (그 상품의 상품 확인 결과 값을 그대로 쓴다).
     *
     * @param optionId       옵션. 조회 결과에 옵션이 없는 상품(거래처 서버)만 null
     * @param qty            주문 수량 (그 상품 개수)
     * @param unitsPerOrder  상품 1개에 든 양 (품목 관리 단위). 예) 우유 1L × 10개 = 10000 (ml)
     * @param unitPrice      상품 1개 가격 (원)
     * @param shippingFee    이 줄의 배송비 (원). 🚨 가정: 줄마다 한 번 센다
     * @param checkedAt      상품을 조회한 시각 (조회 결과의 finishedAt)
     * @param alternative    지정 상품이 아니면 사유, 지정 상품이면 null
     */
    public record Line(@NotNull @Positive Long itemId,
                       @NotBlank @Size(max = 255) String productRef,
                       @NotBlank @Size(max = 100) String productName,
                       @Size(min = 1, max = 100) String optionId,
                       @NotBlank @Size(max = 100) String sellerName,
                       @NotNull @Positive Integer qty,
                       @NotNull @Positive BigDecimal unitsPerOrder,
                       @NotNull @PositiveOrZero BigDecimal unitPrice,
                       @NotNull @PositiveOrZero BigDecimal shippingFee,
                       @NotNull LocalDate expectedArrival,
                       @NotNull OffsetDateTime checkedAt,
                       @Valid Alternative alternative) {}

    /** designatedProductRef = 쓰지 못한 지정 상품. 지정 상품이 없었으면(NO_DESIGNATED_PRODUCT) null */
    public record Alternative(@NotNull PurchaseAlternativeReason reason, @Size(max = 255) String designatedProductRef) {}
}
