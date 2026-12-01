package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Map;

/**
 * 메뉴 개선 추천 한 건 (#185). 추천만 보여 준다 (메뉴 · 레시피 · 판매가를 바꾸지 않는다. 수정은 메뉴 관리에서 사장님이 직접).
 *
 * @param menuName         대상 메뉴의 지금 이름
 * @param menuDeleted      대상 메뉴가 그사이 삭제됐는지
 * @param direction        AI 가 쓴 개선 방향 (가설. 확인된 사실은 current · evidence)
 * @param suggestedName    AI 가 제안한 새 이름 (없으면 null)
 * @param current          지금 단가로 다시 계산한 원가 · 이익 (원가를 계산할 수 없으면 null, 이유는 excludedReason)
 * @param referencePrice   참고 판매가 = 지금 원가 ÷ 목표 원가율, 100원 단위 반올림 (원가를 모르면 null)
 * @param evidence         추천 당시 근거 (Python 이 맥락 값을 옮긴 것, contracts/menu-improve/suggestion.request.json)
 */
public record MenuImproveSuggestionResponse(
        Long suggestionId,
        Long menuId,
        String menuName,
        boolean menuDeleted,
        String direction,
        String suggestedName,
        MenuImproveTargetResponse current,
        MenuImproveTargetResponse.Excluded excludedReason,
        BigDecimal referencePrice,
        BigDecimal referenceCostRate,
        BigDecimal referenceGrossProfit,
        Map<String, Object> evidence,
        Instant createdAt
) {}
