package com.nansogong.dto;

import com.nansogong.model.Menu;
import com.nansogong.model.MenuPriceHistory;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSize;
import com.nansogong.model.MenuSource;
import com.nansogong.model.MenuTemperature;
import com.nansogong.model.MenuType;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 메뉴 응답. 기본 메뉴는 options 에 옵션 목록, 옵션이면 parentMenuId 가 있고 options 는 비어 있다.
 * 원가 · 레시피는 따로 조회한다 (GET …/menus/{menuId}/cost · …/recipe).
 *
 * @param deletedAt    삭제 시각. 삭제되지 않았으면 null (삭제된 메뉴도 목록에 나온다: 메뉴 기록 · 복구용)
 * @param createdAt    등록 시각 (화면의 NEW 표시 · 출시일)
 * @param priceHistory 앱에서 바꾼 판매가 기록 (최근 것부터)
 */
public record MenuResponse(
        Long id,
        String name,
        String category,
        BigDecimal price,
        String spec,
        MenuSaleStatus saleStatus,
        MenuType menuType,
        MenuSource source,
        Long parentMenuId,
        boolean posConnected,          // POS 메뉴와 연결돼 있는지 (화면의 'POS 연결됨' 표시)
        boolean hasRecipe,             // 지금 레시피(valid_to 없음)가 한 줄이라도 있는지. 없으면 판매해도 재고가 차감되지 않는다
        Integer seasonStartMonth,
        Integer seasonEndMonth,
        List<MenuSize> sizes,
        List<MenuTemperature> temperatures,
        Instant deletedAt,
        Instant createdAt,
        List<PriceChange> priceHistory,
        List<MenuOptionResponse> options,
        Integer expectedDailySales     // 하루 예상 판매량 (개 · 잔). 예측 없는 신메뉴의 재고 부족 기준에 쓴다. 없으면 null
) {
    @Schema(name = "MenuPriceChange")
    public record PriceChange(BigDecimal beforePrice, BigDecimal afterPrice, Instant changedAt) {
        public static PriceChange from(MenuPriceHistory history) {
            return new PriceChange(history.getBeforePrice(), history.getAfterPrice(), history.getChangedAt());
        }
    }

    public static MenuResponse from(Menu menu, boolean posConnected, boolean hasRecipe, List<PriceChange> priceHistory, List<MenuOptionResponse> options) {
        return new MenuResponse(menu.getId(), menu.getName(), menu.getCategory(), menu.getPrice(), menu.getSpec(),
                menu.getSaleStatus(), menu.getMenuType(), menu.getSource(), menu.getParentMenuId(), posConnected, hasRecipe,
                menu.getSeasonStartMonth(), menu.getSeasonEndMonth(),
                menu.getSizes().stream().map(MenuSize::valueOf).toList(),
                menu.getTemperatures().stream().map(MenuTemperature::valueOf).toList(),
                menu.getDeletedAt(), menu.getCreatedAt(), priceHistory, options, menu.getExpectedDailySales());
    }
}
