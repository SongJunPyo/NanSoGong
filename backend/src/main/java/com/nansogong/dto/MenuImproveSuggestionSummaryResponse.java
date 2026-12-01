package com.nansogong.dto;

import java.time.Instant;

/** 메뉴 개선 추천 목록 한 줄 (#185, 한 메뉴의 추천 · 최근 것부터) */
public record MenuImproveSuggestionSummaryResponse(Long suggestionId, Long menuId, String suggestedName, String direction, Instant createdAt) {}
