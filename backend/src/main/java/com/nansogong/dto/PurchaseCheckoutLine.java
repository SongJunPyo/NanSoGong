package com.nansogong.dto;

import java.time.LocalDate;

/**
 * 주문서 명령(CREATE_CHECKOUT) 한 줄의 재료 (#408): 주문 대기 줄 + 그 승인 범위의 판매자 · 도착 기한.
 * @param qty 주문할 상품 개수 (구매 단위 정수)
 */
public record PurchaseCheckoutLine(Long lineId, Long approvalId, Long itemId, String productRef, String optionId, String optionName,
                                   int qty, String sellerName, LocalDate deliverBy) {
}
