package com.nansogong.dto;

import com.nansogong.model.ItemUnit;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 쇼핑몰 주문 대기 하나 (#464 · #457 결정 6): 그 쇼핑몰에서 승인한 품목을 모은 보내기 전 발주. [주문서 만들기](#408)를 누르면 주문서 하나로 나간다.
 * 줄은 아직 빼지 않은 것만 담는다.
 *
 * @param purchaseOrderId 주문 대기 발주 번호 (품목 빼기 · 취소 · 주문서 만들기에 쓴다)
 * @param mallKey         제휴 쇼핑몰이면 그 키 (설정 app.purchase.partner-malls), 아니면 null
 * @param itemsAmount     상품 금액 합 = Σ 줄 금액
 * @param shippingFee     줄 배송비 합 (각 후보를 따로 샀을 때. 같이 사면 줄기만 한다)
 * @param maxTotalAmount  금액 상한 = itemsAmount + shippingFee (주문서 총액이 이것을 넘으면 주문하지 않는다)
 * @param expectedArrival 줄 중 가장 늦은 도착 예정일
 */
public record PurchaseQueueResponse(
        Long purchaseOrderId,
        Long supplierId,
        String supplierName,
        String mallKey,
        List<Line> lines,
        BigDecimal itemsAmount,
        BigDecimal shippingFee,
        BigDecimal maxTotalAmount,
        LocalDate expectedArrival,
        Instant createdAt
) {

    /**
     * @param lineId      발주 줄 번호 (품목 빼기에 쓴다)
     * @param approvalId  이 줄을 승인한 결정
     * @param qty         주문할 상품 개수 (구매 단위)
     * @param shippingFee 이 후보를 따로 샀을 때의 배송비
     * @param lineAmount  qty × unitPrice
     */
    @Schema(name = "PurchaseQueueLine")
    public record Line(
            Long lineId,
            Long approvalId,
            Long itemId,
            String itemName,
            ItemUnit unit,
            String productName,
            String productRef,
            String optionId,
            BigDecimal qty,
            BigDecimal unitsPerOrder,
            BigDecimal unitPrice,
            BigDecimal shippingFee,
            BigDecimal lineAmount
    ) {}
}
