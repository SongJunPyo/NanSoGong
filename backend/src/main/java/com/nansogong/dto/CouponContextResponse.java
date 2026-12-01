package com.nansogong.dto;

import com.nansogong.model.CouponDayOfWeek;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * 쿠폰 제안 맥락 (GET /internal/ai-jobs/{jobId}/coupon-context, #150). 예시: contracts/coupon-suggest/context.response.json
 * 모르는 값은 0 이 아니라 null 이다 (원가 · 판매 수량 · 예산).
 */
public record CouponContextResponse(
        CouponSettingsResponse couponSettings,
        SalesPeriod salesPeriod,
        List<Menu> menus,
        List<ActiveCoupon> activeCoupons,
        Budget budget,
        Precheck precheck,
        Map<String, Object> baseSuggestion     // 재생성 작업일 때 이전 제안 (구현-2-7 에서 채운다). 아니면 null
) {
    /** recentSalesQty 를 센 기간 (어제까지 최근 28일) */
    public record SalesPeriod(LocalDate from, LocalDate to) {}

    /**
     * 판매 중인 기본 메뉴 (제외 메뉴 포함)
     * @param unitCost       메뉴 1개 현재 원가. 레시피 · 단가가 없으면 null
     * @param recentSalesQty salesPeriod 동안 판매 수량. 판매를 하루도 받지 못했으면 null (판매 0 과 다르다)
     */
    public record Menu(Long menuId, String name, String category, BigDecimal price, BigDecimal unitCost, Long recentSalesQty) {}

    /** 진행 중 · 예정 쿠폰. menuIds 가 빈 목록이면 매장 전체 메뉴, daysOfWeek 가 빈 목록이면 매일 */
    public record ActiveCoupon(Long couponId, String name, LocalDate validFrom, LocalDate validTo,
                               List<Long> menuIds, List<CouponDayOfWeek> daysOfWeek) {}

    /** 이번 달 예산. 월 예산이 없으면 usedAmount · remainingAmount 는 null */
    public record Budget(YearMonth month, BigDecimal usedAmount, BigDecimal remainingAmount) {}

    public record Precheck(boolean ok, List<CouponIssue> issues) {}
}
