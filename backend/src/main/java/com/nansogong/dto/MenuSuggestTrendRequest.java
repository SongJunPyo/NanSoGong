package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/** 신메뉴 후보의 검색 키워드 트렌드 조회 요청 (#133, POST /internal/ai-jobs/{jobId}/trends). 1~5개, 각 1~100자, 서로 다른 값 */
public record MenuSuggestTrendRequest(
        @NotNull @Size(min = 1, max = 5) List<@NotBlank @Size(max = 100) String> keywords
) {}
