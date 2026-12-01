package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 신메뉴 후보 키워드의 최근 12주 주별 상대 검색 관심도 (#133). 계약 예시: contracts/new-menu/trends.*.json
 * ratio 는 0~100 상대값이다 (검색 횟수 · 판매량이 아니다, 한 번에 조회한 키워드끼리만 비교).
 * 조회하지 못하면 available = false 와 reason(NOT_CONFIGURED · UNAVAILABLE)을 주고 HTTP 는 200 이다 (추천은 트렌드 없이 계속).
 */
public record MenuSuggestTrendResponse(
        boolean available,
        String reason,
        String source,
        boolean mock,
        Instant fetchedAt,
        LocalDate startDate,
        LocalDate endDate,
        String timeUnit,
        List<Keyword> results
) {
    public static final String SOURCE = "NAVER_DATALAB";

    @Schema(name = "MenuSuggestTrendKeyword")
    public record Keyword(String keyword, List<MenuSearchTrendResponse.Point> data) {}

    public static MenuSuggestTrendResponse unavailable(String reason) {
        return new MenuSuggestTrendResponse(false, reason, SOURCE, false, null, null, null, null, List.of());
    }
}
