package com.nansogong.dto;

import java.time.Instant;
import java.time.LocalDate;

/**
 * 오늘은 진행 중이며 비교 대상은 지난주 같은 요일의 하루 전체다. 동시간대 비교가 아니다.
 * 영업 중 증감률만으로 개선/악화를 판단하지 않는다. 예보를 현재 실측으로 바꾸지 않는다.
 */
public record HomeOverviewResponse(
        Long storeId, String storeName, LocalDate businessDate, String timezone, Instant fetchedAt,
        String comparisonBasis, HomeDataSection<SalesSummaryResponse> sales, HomeDataSection<WeatherResponse> weather
) {}
