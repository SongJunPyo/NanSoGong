package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 묶음 전체가 같은 기준으로 정규화된 시계열이다. 페이지로 나눠 독립적인 검색 횟수처럼 비교하지 않는다. */
public record MenuSearchTrendResponse(
        Long storeId,
        String source,
        boolean mock,
        Instant fetchedAt,
        LocalDate startDate,
        LocalDate endDate,
        String timeUnit,
        List<Group> results
) {
    @Schema(name = "MenuSearchTrendGroup")
    public record Group(String title, List<String> keywords, List<Point> data) {}

    @Schema(name = "MenuSearchTrendPoint")
    public record Point(LocalDate period, @Schema(description = "검색 횟수가 아닌 0~100 상대 검색 관심도") BigDecimal ratio) {}
}
