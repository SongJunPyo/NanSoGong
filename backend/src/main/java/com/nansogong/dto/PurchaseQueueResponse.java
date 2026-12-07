package com.nansogong.dto;

import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseOrderChannel;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 주문 대기 하나 (#464 · #457 결정 6): 그 거래처에서 승인한 품목을 모은 보내기 전 발주.
 * 쇼핑몰(BROWSER)은 [주문서 만들기](#408)를 누르면 주문서 하나로 나가고, 단골 가게(MANUAL, #423)는 가게에 연락해 주문한 뒤 결과를 입력한다.
 * 줄은 아직 빼지 않은 것만 담는다.
 *
 * @param purchaseOrderId 주문 대기 발주 번호 (품목 빼기 · 취소 · 주문서 만들기에 쓴다)
 * @param mallKey         제휴 쇼핑몰이면 그 키 (설정 app.purchase.partner-malls), 아니면 null
 * @param itemsAmount     상품 금액 합 = Σ 줄 금액. 단가를 모르는 단골 가게 줄이 있으면 null
 * @param shippingFee     줄 배송비 합 (각 후보를 따로 샀을 때. 같이 사면 줄기만 한다)
 * @param maxTotalAmount  금액 상한 = itemsAmount + shippingFee (주문서 총액이 이것을 넘으면 주문하지 않는다). itemsAmount 가 null 이면 null
 * @param expectedArrival 줄 중 가장 늦은 도착 예정일
 * @param orderMethod     BROWSER(쇼핑몰) · MANUAL(단골 가게)
 * @param supplierContact 단골 가게 연락처 (전화 · 문자 연결용, 쇼핑몰은 null). 화면에만 쓴다
 * @param pricedAmount    단가를 아는 줄만 더한 상품 금액 (itemsAmount 가 null 일 때 함께 보여 준다)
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
        Instant createdAt,
        PurchaseOrderChannel orderMethod,
        String supplierContact,
        BigDecimal pricedAmount
) {

    /**
     * @param lineId      발주 줄 번호 (품목 빼기에 쓴다)
     * @param approvalId  이 줄을 승인한 결정
     * @param qty         주문할 상품 개수 (구매 단위)
     * @param purchaseUnit 구매 단위 이름 (예: 팩). 단골 가게 연락 문자 · 결과 입력에 쓴다
     * @param shippingFee 이 후보를 따로 샀을 때의 배송비
     * @param lineAmount  qty × unitPrice (단가를 모르는 단골 가게 줄은 unitPrice · lineAmount 가 null)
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
            BigDecimal lineAmount,
            String purchaseUnit
    ) {}
}
