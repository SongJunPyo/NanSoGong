package com.nansogong.model;

/**
 * 쿠폰 운영 목표 (store.coupon_settings.goal, 쿠폰 조건 goal) — 쿠폰 조건 칸 기준으로 나눈다 (#258).
 * 목표 = AI 가 <b>주로</b> 고르는 칸이다. 다른 칸(예: SLOW_HOURS 인데 메뉴 지정)을 막지는 않는다.
 * <ul>
 *   <li>SLOW_HOURS 한가한 시간대 매출 — timeRanges, 근거 salesByHour</li>
 *   <li>SLOW_DAYS 한가한 요일 매출 — daysOfWeek, 근거 salesByWeekday</li>
 *   <li>SLOW_MENUS 덜 팔리는 메뉴 판매 — menuIds, 근거 메뉴별 판매 수량</li>
 * </ul>
 * 재방문 · 신규 고객은 손님 단위 자료가 생기면 다시 추가한다
 */
public enum CouponGoal {
    SLOW_HOURS, SLOW_DAYS, SLOW_MENUS
}
