package com.nansogong.dto;

import com.nansogong.model.ItemUnit;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 메뉴 개선 추천 맥락 (#185, GET /internal/ai-jobs/{jobId}/menu-improve-context). 계약 예시: contracts/menu-improve/context.response.json
 * 대상 메뉴는 작업 입력의 menuId 다. 작업을 시작한 뒤 단가가 바뀌어 지금은 후보가 아닐 수 있다 (target.reasons 가 빈 목록).
 *
 * @param target     대상 메뉴의 지금 / 비교 시점 원가 · 이익 (서버 계산)
 * @param lines      지금 기본 레시피 재료별 사용량 · 지금 단가 · 비교 시점 단가 (단가를 모르면 null)
 * @param menuNames  이 매장의 모든 기본 메뉴 이름 (판매 중지 · 삭제 포함, 대상 메뉴 포함). 새 이름이 겹치지 않게
 */
public record MenuImproveContextResponse(
        LocalDate baseDate,
        LocalDate comparedDate,
        MenuImproveTargetResponse target,
        List<Line> lines,
        List<String> menuNames
) {
    @Schema(name = "MenuImproveContextLine")
    public record Line(Long itemId, String itemName, ItemUnit unit, BigDecimal quantity, BigDecimal unitCost, BigDecimal previousUnitCost) {}
}
