package com.nansogong.model;

import java.time.DayOfWeek;

/** 쿠폰을 쓸 수 있는 요일 (contracts/coupon-suggest). 빈 목록이면 매일 */
public enum CouponDayOfWeek {
    MON, TUE, WED, THU, FRI, SAT, SUN;

    public DayOfWeek toDayOfWeek() {
        return DayOfWeek.of(ordinal() + 1);
    }

    public static CouponDayOfWeek from(DayOfWeek day) {
        return values()[day.getValue() - 1];
    }
}
