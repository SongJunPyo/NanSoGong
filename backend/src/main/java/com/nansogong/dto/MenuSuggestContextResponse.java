package com.nansogong.dto;

import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSaleStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 신메뉴 추천 맥락 (#133, GET /internal/ai-jobs/{jobId}/menu-suggest-context). 계약 예시: contracts/new-menu/context.response.json
 * AI 는 DB 를 직접 보지 않으므로 이 응답에 든 것만 안다. 모르는 값은 null 이고 0 으로 채우지 않는다.
 *
 * @param items    사용 중 품목과 현재 단가 (레시피 초안 맥락과 같은 칸) + 지금 추정 재고
 * @param menus    모든 기본 메뉴. 판매 중지 · 삭제 메뉴도 넣는다 (같은 이름을 다시 추천하지 않게)
 * @param categories 매장의 모든 메뉴 분류와 음료 · 푸드 구분 (메뉴가 없는 분류도). AI 가 고른 메뉴 종류에 맞는 분류를 고르게
 * @param sales   어제까지 최근 28일과 그 앞 28일의 인기 · 부진 메뉴. 받은 날이 하나도 없으면 null
 * @param dataGaps 부족한 자료 코드: SALES_NOT_RECEIVED · SALES_PARTIAL · MISSING_UNIT_COST · STOCK_NOT_PROVIDED
 *                 (STOCK_NOT_PROVIDED 는 사용 중 품목의 stock 이 모두 null 일 때만 온다. 일부만 null 이면 Python 이 품목별로 "재고 모름" 을 표시한다, #234)
 */
public record MenuSuggestContextResponse(
        List<Item> items,
        List<Menu> menus,
        List<Category> categories,
        Sales sales,
        List<String> dataGaps
) {
    /** group: DRINK(음료) · FOOD(푸드) */
    @Schema(name = "MenuSuggestContextCategory")
    public record Category(String name, MenuGroup group) {}

    /**
     * stock: 지금 추정 재고 (관리 단위, InventoryStockService.currentStocks). 기준점(초기 재고 · 실사)이 없으면 null (0 이 아니다).
     * 장부가 실제보다 많이 빠졌으면 음수일 수 있다 (재고 화면의 확인 필요)
     */
    @Schema(name = "MenuSuggestContextItem")
    public record Item(Long itemId, String name, ItemUnit unit, BigDecimal unitCost, ItemCostSource costSource, BigDecimal stock) {}

    @Schema(name = "MenuSuggestContextMenu")
    public record Menu(Long menuId, String name, String category, BigDecimal price, MenuSaleStatus saleStatus, boolean deleted,
                       List<RecipeContextResponse.Line> recipe) {}

    /** received: 최근 28일을 모두 받았는지 · previousReceived: 비교 28일을 모두 받았는지 */
    @Schema(name = "MenuSuggestContextSales")
    public record Sales(LocalDate from, LocalDate to, LocalDate previousFrom, LocalDate previousTo,
                        boolean received, boolean previousReceived, List<SalesMenu> popular, List<SalesMenu> poor) {}

    /** changeRate: 판매량 증감률 % (두 기간을 모두 받았을 때만, 아니면 null) */
    @Schema(name = "MenuSuggestContextSalesMenu")
    public record SalesMenu(Long menuId, String menuName, String category, Long quantity, BigDecimal changeRate) {}
}
