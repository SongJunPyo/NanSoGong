package com.nansogong.dto;

import com.nansogong.model.PurchaseAlternativeReason;
import com.nansogong.model.PurchaseDesignatedOutcome;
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
 * Python 이 만든 발주 계획 = 검증 요청 (#305 · #463, 품목 하나의 후보 목록). 예시: contracts/purchase-suggest/validate.request.json
 * 형식이 틀리면 400, 내용이 틀린 것은 200 + issues (AI 가 고칠 수 있게). 금액 · 수량은 숫자 · 숫자 글자 모두 받는다.
 * 후보 수 상한(2개)은 내용 문제(TOO_MANY_CANDIDATES)로 알린다. 여기 @Size 는 요청 크기 한도다
 *
 * @param itemId     이 작업의 품목
 * @param designated 주 거래처 지정 상품을 확인한 결과
 * @param candidates 후보 (1 ~ 2개)
 */
public record PurchasePlanRequest(@NotNull @Positive Long itemId, @NotNull @Valid Designated designated,
                                  @NotEmpty @Size(max = 10) List<@NotNull @Valid Candidate> candidates) {

    /** productRef = 지정 상품 코드. 지정 상품이 없으면(NO_DESIGNATED_PRODUCT · 주소만 있음) null */
    public record Designated(@NotNull @Positive Long supplierId, @Size(max = 255) String productRef, @NotNull PurchaseDesignatedOutcome outcome) {}

    /**
     * 후보 하나 (그 상품의 상품 확인 결과 값을 그대로 쓴다). 쇼핑몰은 supplierId 와 mallKey 중 정확히 하나 (아니면 400).
     *
     * @param optionId       옵션. 조회 결과에 옵션이 없는 상품(거래처 서버)만 null
     * @param qty            주문 수량 (그 상품 개수)
     * @param unitsPerOrder  상품 1개에 든 양 (품목 관리 단위). 예) 우유 1L × 10개 = 10000 (ml)
     * @param unitPrice      상품 1개 가격 (원)
     * @param shippingFee    이 후보의 배송비 (원)
     * @param checkedAt      상품을 조회한 시각 (조회 결과의 finishedAt)
     * @param alternative    지정 상품이 아니면 사유, 지정 상품이면 null
     */
    public record Candidate(@Positive Long supplierId,
                            @Size(min = 1, max = 50) String mallKey,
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
                            @Valid Alternative alternative) {

        /** 쇼핑몰이 정확히 하나로 정해졌는지 (supplierId 와 mallKey 중 하나만) */
        public boolean hasOneShop() {
            return (supplierId == null) != (mallKey == null);
        }
    }

    /** designatedProductRef = 쓰지 못한 지정 상품. 지정 상품이 없었으면(NO_DESIGNATED_PRODUCT) null */
    public record Alternative(@NotNull PurchaseAlternativeReason reason, @Size(max = 255) String designatedProductRef) {}
}
