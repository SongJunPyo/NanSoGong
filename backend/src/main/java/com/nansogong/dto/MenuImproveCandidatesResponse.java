package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 메뉴 개선 추천 후보 (#185, GET /api/stores/{storeId}/menus/improve-candidates).
 * 판매 중인 기본 메뉴 중 원가율이 목표보다 높거나 1개당 이익이 비교 시점보다 profitDropRate % 이상 줄어든 메뉴.
 * 원가를 계산할 수 없는 메뉴는 excluded 로 따로 준다 (보완하면 판단할 수 있다). 문제없는 메뉴는 어느 쪽에도 넣지 않는다.
 *
 * @param baseDate       기준 날짜 (한국)
 * @param comparedDate   비교 시점 날짜 (기준 28일 전)
 * @param profitDropRate 이익 감소 기준 %
 */
public record MenuImproveCandidatesResponse(
        LocalDate baseDate,
        LocalDate comparedDate,
        BigDecimal profitDropRate,
        List<MenuImproveTargetResponse> candidates,
        List<Excluded> excluded
) {
    public record Excluded(Long menuId, String name, MenuImproveTargetResponse.Excluded reason) {}
}
