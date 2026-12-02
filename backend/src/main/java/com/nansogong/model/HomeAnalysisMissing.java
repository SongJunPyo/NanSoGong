package com.nansogong.model;

/**
 * 홈 AI 운영 분석 맥락의 부족한 자료 코드 (#165). Python 은 결과의 missing 에 그대로 옮긴다.
 * 받지 못한 자료를 0 으로 보지 않게 하는 표시다. 계약: contracts/home-analysis/README.md
 */
public enum HomeAnalysisMissing {
    SALES_UNAVAILABLE,          // 매출을 읽지 못했다 → sales 가 null
    SALES_NOT_RECEIVED,         // 오늘 판매 자료를 아직 받지 못했다 → 오늘 매출 · 건수가 null
    COMPARE_SALES_NOT_RECEIVED, // 지난주 같은 요일 판매 자료가 없다 → 비교 값 · 증감이 null
    INVENTORY_UNAVAILABLE,      // 재고를 읽지 못했다 → inventory 가 null
    INVENTORY_NOT_INITIALIZED,  // 초기 재고(기준점)가 없는 품목이 있다 → 그 품목의 추정 재고가 null
    RECEIVING_UNAVAILABLE,      // 미입고 발주를 읽지 못했다 → receiving 이 null
    WEATHER_UNAVAILABLE,        // 날씨를 읽지 못했다 (주소 미설정 포함) → weather 가 null
    HOLIDAY_UNAVAILABLE         // 공휴일을 읽지 못했다 → upcomingHolidays 가 null
}
