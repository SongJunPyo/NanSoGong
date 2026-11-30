package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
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
 * 직접 발주 등록 요청 (UF-13 직접 주문 등록). 사장님이 밖에서 이미 주문한 내용을 앱에 남긴다.
 * 거래처는 supplierId 또는 supplierName 중 하나. 둘 다 있으면 supplierId 를 쓴다.
 * 이름이면 이 매장에서 같은 이름을 찾고, 없으면 새 거래처(REGISTERED · MANUAL)를 만든다.
 * 금액(subtotal · totalAmount)은 서버가 계산한다.
 *
 * @param orderedAt  주문 시각 (offset 이 붙은 ISO 8601). 없으면 지금. 미래면 400
 * @param shippingFee 배송비. 없으면 0 으로 보지 않고 비워 둔다 (모름)
 */
public record PurchaseOrderCreateRequest(
        Long supplierId,
        @Size(max = 100) String supplierName,
        @NotEmpty @Size(max = 100) @Valid List<Line> lines,
        @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal shippingFee,
        OffsetDateTime orderedAt,
        LocalDate expectedArrival,
        @Size(max = 100) String externalOrderRef
) {
    /**
     * 수량 · 단가는 구매 단위(팩) 기준.
     * @param unitsPerOrder 구매 단위 1개 = 관리 단위 몇 개 (우유 1팩 = 1000ml). 없으면 품목의 포장 크기(packSize). 둘 다 없으면 400
     * @param purchaseUnit  구매 단위 이름 (팩 · 박스). 없으면 품목의 구매 단위. 둘 다 없으면 400
     */
    @Schema(name = "PurchaseOrderCreateLine")   // Swagger 이름 (Line 이 여러 개라 설명서에서 서로 덮어쓰지 않게)
    public record Line(
            @NotNull Long itemId,
            @NotNull @Positive @Digits(integer = 16, fraction = 3) BigDecimal quantity,
            @Positive @Digits(integer = 16, fraction = 3) BigDecimal unitsPerOrder,
            @NotNull @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal unitPrice,
            @NotBlank @Size(max = 100) String productName,
            @Size(max = 255) String productRef,
            @Size(max = 10) String purchaseUnit
    ) {}
}
