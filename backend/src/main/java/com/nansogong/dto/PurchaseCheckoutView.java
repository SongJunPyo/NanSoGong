package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 발주 상세의 쇼핑몰 주문서 (#408). 주문서 실행이 없으면 발주 상세의 checkout 은 null.
 *
 * @param state   CREATING(주문서 만드는 중) · AWAITING_PAYMENT(결제만 남음) · CHECKING_PAYMENT(결제 확인 중) · PAID(결제 완료)
 *                · FAILED(만들지 못했거나 결제 없이 만료되어 주문 대기로 돌아감, message 에 안내)
 * @param message 사장님 안내 (실패 이유 · 재연결 안내). 없으면 null
 */
public record PurchaseCheckoutView(String state, String checkoutId, String checkoutUrl, Instant checkoutExpiresAt, BigDecimal totalAmount,
                                   BigDecimal shippingFee, List<Excluded> excludedItems, String message) {

    /** 주문서에 담지 못한 품목 (품절 등). 그 품목은 다시 제안한다 */
    public record Excluded(Long itemId, String itemName, String reason) {}
}
