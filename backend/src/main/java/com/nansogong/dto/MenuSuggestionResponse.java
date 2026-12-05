package com.nansogong.dto;

import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSuggestDirection;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;
import java.util.Map;

/**
 * 신메뉴 추천 한 건 (#133, UF-16 3단계). AI 가 만든 내용(이름 · 레시피 초안 · 이유)과 서버가 지금 다시 계산한 값(재료 연결 · 원가 · 추천 판매가)을 함께 준다.
 * 금액은 모두 서버 계산이다 (AI 가 만들지 않는다). 계산할 수 없으면 null 과 costStatus 로 이유를 알린다.
 *
 * @param costStatus            COMPLETE(원가 계산됨) · NEW_ITEMS(매장에 없는 새 재료가 있음) · MISSING_COST(단가 없는 품목이 있음)
 *                              · INVALID(재료 연결 · 단위가 맞지 않는 줄이 있음)
 * @param cost                  지금 단가로 다시 계산한 1개 원가 (COMPLETE 일 때만)
 * @param targetCostRate        추천 판매가에 쓴 목표 원가율 %
 * @param targetCostRateDefault 매장이 정하지 않아 기본값(30%)을 썼는지
 * @param suggestedPrice        추천 판매가 = 원가 ÷ 목표 원가율, 100원 단위 반올림 (원가를 모르면 null)
 * @param categoryPrice         같은 카테고리 기존 메뉴(삭제 · 판매 중지 제외)의 판매가 범위. 없으면 null
 * @param sales                 AI 가 근거로 받은 판매 분석 그대로 (없으면 null)
 * @param trends                AI 가 조회한 트렌드 그대로 (없으면 null). ratio 는 상대 검색 관심도다
 * @param dataGaps              맥락의 부족한 자료 코드 그대로
 * @param baseDate              AI 가 계절 판단에 쓴 한국 날짜 (YYYY-MM-DD, 없으면 null)
 * @param focus                 사장님이 적은 하고 싶은 말 (없으면 null)
 * @param direction             추천 방향 STOCK · TREND (#480). 방향 없이 시작한 추천 · 이전 추천은 null
 * @param menuGroup             사장님이 고른 메뉴 종류 DRINK · FOOD (없으면 null)
 * @param selectedItems         STOCK 에서 고른 재료 (추천 당시 이름). 그 밖에는 빈 목록
 * @param keyword               TREND 에서 고른 트렌드 키워드 (없으면 null)
 * @param addedMenuId           이 추천으로 추가한 메뉴. 아직이면 null
 */
public record MenuSuggestionResponse(
        Long suggestionId,
        String menuName,
        String category,
        MenuGroup categoryGroup,
        String description,
        String reason,
        List<String> keywords,
        List<Line> lines,
        String costStatus,
        BigDecimal cost,
        BigDecimal targetCostRate,
        boolean targetCostRateDefault,
        BigDecimal suggestedPrice,
        BigDecimal suggestedCostRate,
        BigDecimal suggestedGrossProfit,
        PriceRange categoryPrice,
        Map<String, Object> sales,
        Map<String, Object> trends,
        List<String> dataGaps,
        String baseDate,
        String focus,
        MenuSuggestDirection direction,
        MenuGroup menuGroup,
        List<SelectedItem> selectedItems,
        String keyword,
        Long addedMenuId,
        Instant createdAt
) {
    @Schema(name = "MenuSuggestionSelectedItem")
    public record SelectedItem(Long itemId, String itemName) {}

    /**
     * @param itemId   지금 연결되는 매장 품목 (새 재료 · 못 찾음이면 null)
     * @param quantity · unit 관리 단위로 바꾼 사용량 · 단위 (G · ML · EA). 바꾸지 못한 줄은 AI 초안의 수량 · 단위 그대로
     * @param reason   ok 가 false 거나 새 재료일 때 코드 (레시피 초안 검증과 같다: NEW_ITEM · ITEM_NOT_FOUND …)
     */
    @Schema(name = "MenuSuggestionLine")
    public record Line(Long itemId, String itemName, BigDecimal quantity, String unit, boolean ok, String reason, BigDecimal unitCost) {}

    @Schema(name = "MenuSuggestionPriceRange")
    public record PriceRange(BigDecimal min, BigDecimal max, int count) {}
}
