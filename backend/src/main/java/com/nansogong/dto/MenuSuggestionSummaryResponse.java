package com.nansogong.dto;

import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSuggestDirection;

import java.time.Instant;

/**
 * 신메뉴 추천 목록의 한 줄 (#133). addedMenuId 가 있으면 이미 메뉴로 추가했다.
 * direction · menuGroup 은 추천을 시작할 때 고른 방향 · 메뉴 종류 (#480, 없으면 null)
 */
public record MenuSuggestionSummaryResponse(
        Long suggestionId,
        String menuName,
        String category,
        String reason,
        MenuSuggestDirection direction,
        MenuGroup menuGroup,
        Long addedMenuId,
        Instant createdAt
) {}
