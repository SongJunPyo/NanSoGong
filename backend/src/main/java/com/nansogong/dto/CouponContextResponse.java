package com.nansogong.dto;

import com.nansogong.model.CouponDayOfWeek;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;

/**
 * 쿠폰 제안 맥락 (GET /internal/ai-jobs/{jobId}/coupon-context, #150). 예시: contracts/coupon-suggest/context.response.json
 * 모르는 값은 0 이 아니라 null 이다 (원가 · 판매 · 예산 · 대상 메뉴).
 */
public record CouponContextResponse(
        CouponSettingsResponse couponSettings,
        SalesPeriod salesPeriod,
        List<Menu> menus,
        List<SalesHourSales> salesByHour,          // salesPeriod 동안 한국 시간 0 ~ 23시별 24줄. 판매를 받지 못했으면 null
        List<WeekdaySales> salesByWeekday,         // 요일별 (월 → 일). 받은 날이 없는 요일은 줄이 없다. 판매를 받지 못했으면 null (#258)
        List<ActiveCoupon> activeCoupons,
        Budget budget,
        Precheck precheck,
        Map<String, Object> baseSuggestion         // 재생성 작업일 때 이전 제안 (구현-2-7 에서 채운다). 아니면 null
) {
    /**
     * recentSalesQty · salesByHour 를 센 기간 (어제까지 최근 28일)
     * @param receivedDays 그 기간 중 판매를 받은 날 수. 기간 일수보다 적으면 판매량이 일부 날짜 것이다
     */
    public record SalesPeriod(LocalDate from, LocalDate to, int receivedDays) {}

    /**
     * 판매 중인 기본 메뉴 (제외 메뉴 포함)
     * @param unitCost        메뉴 1개 현재 원가. 레시피 · 단가가 없으면 null
     * @param maxUnitDiscount 1개당 할인할 수 있는 최대 금액 = (판매가 − 원가) × 50%, 원 미만 버림 (0 미만이면 0). 원가를 모르면 null
     * @param recentSalesQty  salesPeriod 동안 판매 수량. 판매를 하루도 받지 못했으면 null (판매 0 과 다르다)
     */
    public record Menu(Long menuId, String name, String category, BigDecimal price, BigDecimal unitCost,
                       BigDecimal maxUnitDiscount, Long recentSalesQty) {}

    /** 요일별 판매 (MON ~ SUN). days는 받은 날 수, averageOrders는 하루 평균 주문 수(소수 둘째 자리 반올림)다 */
    public record WeekdaySales(CouponDayOfWeek dayOfWeek, long orders, BigDecimal salesAmount, int days, BigDecimal averageOrders) {}

    /**
     * 진행 중 · 예정 쿠폰
     * @param menuIds    적용 메뉴. null 이면 대상 불명 (예전 쿠폰이 "음료 전체"처럼 글로만 적음 → 충돌 판단에서 뺀다)
     * @param daysOfWeek 빈 목록이면 매일
     * @param timeRanges 빈 목록이면 하루 종일
     */
    public record ActiveCoupon(Long couponId, String name, LocalDate validFrom, LocalDate validTo,
                               List<Long> menuIds, List<CouponDayOfWeek> daysOfWeek, List<CouponTimeRange> timeRanges) {}

    /** 이번 달 예산. 월 예산이 없거나, 할인 부담을 계산할 수 없는 쿠폰이 있으면 usedAmount · remainingAmount 는 null */
    public record Budget(YearMonth month, BigDecimal usedAmount, BigDecimal remainingAmount) {}

    public record Precheck(boolean ok, List<CouponIssue> issues) {}
}
