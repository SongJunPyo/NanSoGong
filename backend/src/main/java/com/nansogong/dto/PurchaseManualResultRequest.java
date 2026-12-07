package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

import java.math.BigDecimal;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 단골 가게 주문 결과 입력 (#423): 가게에 연락해 실제로 주문한 내용. 주문 대기에 남은 품목을 모두 보낸다.
 *
 * @param items       품목마다 실제 수량 · 단가. 주문하지 않은 품목은 qty 0 (단가는 보지 않는다)
 * @param shippingFee 배송비 (없으면 null)
 * @param orderedAt   주문한 시각 (없으면 지금, 미래면 400)
 */
public record PurchaseManualResultRequest(
        @NotEmpty @Size(max = 100) List<@NotNull @Valid Line> items,
        @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal shippingFee,
        OffsetDateTime orderedAt
) {

    /**
     * @param purchaseOrderItemId 주문 대기 줄 번호 (발주 상세 lines[].id · 주문 대기 lines[].lineId)
     * @param qty                 실제 주문 수량 (구매 단위, 직접 발주와 같다). 0 = 주문 안 함
     * @param unitPrice           구매 단위 1개 단가 (qty > 0 이면 필수)
     */
    public record Line(@NotNull Long purchaseOrderItemId,
                       @NotNull @PositiveOrZero @Digits(integer = 16, fraction = 3) BigDecimal qty,
                       @PositiveOrZero @Digits(integer = 17, fraction = 2) BigDecimal unitPrice) {}
}
