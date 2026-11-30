package com.nansogong.dto;

import java.time.Instant;

/** 신메뉴 추천 목록의 한 줄 (#133). addedMenuId 가 있으면 이미 메뉴로 추가했다 */
public record MenuSuggestionSummaryResponse(
        Long suggestionId,
        String menuName,
        String category,
        String reason,
        Long addedMenuId,
        Instant createdAt
) {}
