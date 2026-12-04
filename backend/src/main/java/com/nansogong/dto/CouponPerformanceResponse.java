package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** collection: 쿠폰의 POS 연동에서 조회 기간의 사용 기록을 어디까지 받았는지 (#239). 판매 동기화와 독립적이다. */
public record CouponPerformanceResponse(Long storeId, LocalDate from, LocalDate to, Instant asOf,
                                       CouponPerformanceItem item, CouponCollectionStatus collection, Comparison comparison) {
    /** 매장 전체 영업일 매출의 관측 비교다. 대상 메뉴·요일·시간대만의 효과가 아니다. */
    public record Comparison(String basis, boolean comparable, Window before, Window during,
                             SalesSummaryResponse.Change salesChange, SalesSummaryResponse.Change orderChange,
                             List<String> limitations) {}
    public record Window(LocalDate from, LocalDate to, int calendarDays, long receivedDays, boolean complete,
                         boolean inProgress, Long orderCount, BigDecimal salesAmount) {}
}
