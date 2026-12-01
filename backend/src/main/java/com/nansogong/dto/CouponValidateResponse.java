package com.nansogong.dto;

import java.math.BigDecimal;
import java.util.List;

/**
 * 쿠폰 조건 검증 결과 (#150). 예시: contracts/coupon-suggest/validate.*.response.json
 * 숫자는 모두 Spring 이 계산한다. AI 는 calculated 를 만들거나 고치지 않는다.
 */
public record CouponValidateResponse(boolean valid, List<CouponIssue> issues, Calculated calculated) {

    /**
     * @param menus                요청 menuIds 순서. 맥락에 없는 메뉴(UNKNOWN_MENU)는 빠진다
     * @param maxDiscountAmount    min(issueQty, usageLimitQty) × 메뉴별 할인액 중 가장 큰 값
     * @param budgetRemainingAfter validFrom 이 속한 달의 남은 예산 − maxDiscountAmount. 넘으면 음수, 월 예산이 없으면 null
     */
    public record Calculated(List<MenuCalc> menus, BigDecimal maxDiscountAmount, BigDecimal budgetRemainingAfter) {}

    /**
     * @param couponPrice 판매가 − 할인액. 0 이하면 null (DISCOUNT_EXCEEDS_PRICE)
     * @param marginRate  (couponPrice − unitCost) ÷ couponPrice × 100, 소수 첫째 자리 HALF_UP. 원가를 모르거나 couponPrice 가 null 이면 null
     */
    public record MenuCalc(Long menuId, BigDecimal price, BigDecimal discountAmount, BigDecimal couponPrice,
                           BigDecimal unitCost, BigDecimal marginRate) {}
}
