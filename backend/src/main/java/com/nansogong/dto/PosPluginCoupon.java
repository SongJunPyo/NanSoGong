package com.nansogong.dto;

/**
 * 장바구니에 쓸 수 있는 쿠폰 하나 (#393). 쿠폰 1번 사용 = 메뉴 1개 할인 (contracts/coupon-suggest maxDiscountAmount 와 같은 기준)
 *
 * @param code           POS 쿠폰 식별자 (NSG-{couponId})
 * @param discountAmount 이 장바구니에서의 할인액 (원). 대상 메뉴 중 할인이 가장 큰 메뉴 1개 기준
 * @param itemId         할인을 받는 토스 상품 ID
 * @param discountTitle  토스 주문 할인에 넣을 이름
 */
public record PosPluginCoupon(Long couponId, String code, String name, long discountAmount, String itemId, String itemTitle, String discountTitle) {}
