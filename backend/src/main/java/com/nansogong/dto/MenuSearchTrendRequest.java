package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;

import java.time.LocalDate;
import java.util.List;

/** 조회 후보를 직접 지정한다. 네이버가 인기 메뉴 목록을 자동으로 골라주는 API가 아니다. */
public record MenuSearchTrendRequest(
        @NotNull LocalDate startDate,
        @NotNull LocalDate endDate,
        @NotNull @Pattern(regexp = "date|week|month") String timeUnit,
        @NotNull @Size(min = 1, max = 5) List<@NotNull @Valid KeywordGroup> keywordGroups
) {
    @Schema(name = "MenuSearchTrendKeywordGroup")
    public record KeywordGroup(
            @NotBlank @Size(max = 100) String groupName,
            @NotNull @Size(min = 1, max = 20) List<@NotBlank @Size(max = 100) String> keywords
    ) {}
}
