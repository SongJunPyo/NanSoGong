package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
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
 * 입고 확정 요청 (UF-14 1 ~ 3). 한 발주의 여러 줄을 한 번에 확정한다. 하나라도 틀리면 전부 400 (아무것도 저장하지 않음).
 * 수량은 구매 단위(팩). arrivedQty = normalQty + damagedQty + wrongQty 여야 하고, 남은 수량(주문 − 이전 도착 합)을 넘을 수 없다.
 * 정상 수량만 재고에 더한다.
 */
public record PurchaseReceiptRequest(
        @NotEmpty @Size(max = 100) @Valid List<Line> lines
) {
    /**
     * @param damagedQty · wrongQty 없으면 0
     * @param arrivedAt  실제 도착 시각 (재고 장부의 발생 시각). 없으면 확정 시각. 미래면 400
     * @param expiryDate 이번 입고분 소비기한 (저장만 한다)
     */
    @Schema(name = "PurchaseReceiptLine")
    public record Line(
            @NotNull Long purchaseOrderItemId,
            @NotNull @Positive @Digits(integer = 16, fraction = 3) BigDecimal arrivedQty,
            @NotNull @PositiveOrZero @Digits(integer = 16, fraction = 3) BigDecimal normalQty,
            @PositiveOrZero @Digits(integer = 16, fraction = 3) BigDecimal damagedQty,
            @PositiveOrZero @Digits(integer = 16, fraction = 3) BigDecimal wrongQty,
            OffsetDateTime arrivedAt,
            LocalDate expiryDate,
            @Size(max = 500) String issueNote
    ) {}
}
