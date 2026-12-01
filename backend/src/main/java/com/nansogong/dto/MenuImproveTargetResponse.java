package com.nansogong.dto;

import com.nansogong.model.MenuCostGroup;

import java.math.BigDecimal;
import java.util.List;

/**
 * 메뉴 개선 추천 (#185) 대상 판단: 메뉴 1개의 지금 원가 · 이익과 비교 시점(28일 전)의 원가 · 이익.
 * 후보 목록 · Python 맥락 · 추천 상세가 같은 모양을 쓴다. 금액은 서버가 계산한다 (AI 가 만들지 않는다).
 *
 * @param costGroup            목표 원가율 그룹. 카테고리를 등록하지 않은 메뉴는 null (매장 기본 목표 원가율)
 * @param costRate             지금 원가율 % (소수 첫째 자리)
 * @param targetCostRate       이 메뉴에 적용하는 목표 원가율 %
 * @param targetCostRateDefault 매장이 정하지 않아 서버 기본값을 쓰는지
 * @param grossProfit          지금 1개당 이익 = 판매가 − 원가
 * @param previousPrice        비교 시점의 판매가 (가격 변경 기록으로 되짚는다). 비교할 수 없으면 previous* 는 모두 null
 * @param previousCost         비교 시점의 레시피 × 그 시점 단가
 * @param profitChangeRate     1개당 이익 증감률 % (소수 첫째 자리). 비교 시점 이익이 0 이하이거나 비교할 수 없으면 null
 * @param reasons              개선 후보인 이유. 비어 있으면 후보가 아니다
 */
public record MenuImproveTargetResponse(
        Long menuId,
        String name,
        String category,
        MenuCostGroup costGroup,
        BigDecimal price,
        BigDecimal cost,
        BigDecimal costRate,
        BigDecimal targetCostRate,
        boolean targetCostRateDefault,
        BigDecimal grossProfit,
        BigDecimal previousPrice,
        BigDecimal previousCost,
        BigDecimal previousGrossProfit,
        BigDecimal profitChangeRate,
        List<Reason> reasons
) {
    public enum Reason {
        COST_RATE_OVER_TARGET,   // 지금 원가율이 목표 원가율보다 높다
        PROFIT_DROPPED           // 1개당 이익이 비교 시점보다 기준 비율 이상 줄었다
    }

    /** 원가를 계산할 수 없어 판단하지 못한 이유 */
    public enum Excluded {
        NO_RECIPE,     // 레시피 없음
        MISSING_COST,  // 단가 없는 품목이 있음
        NO_PRICE       // 판매가가 0 이하
    }
}
