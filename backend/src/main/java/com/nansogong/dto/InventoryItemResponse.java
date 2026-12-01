package com.nansogong.dto;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.Instant;

/**
 * 품목 응답. Entity 를 그대로 내보내지 않는다.
 * unitCost = 저장된 관리 단위 1당 단가 (없으면 null).
 * packPrice = unitCost × packSize 를 원 단위로 반올림한 구매 단위 1개 가격 (둘 중 하나가 없으면 null). 따로 저장하지 않는다
 */
public record InventoryItemResponse(
        Long id,
        String name,
        ItemType itemType,
        String category,
        ItemUnit unit,
        String purchaseUnit,
        BigDecimal packSize,
        BigDecimal unitCost,
        BigDecimal packPrice,
        boolean active,
        Instant createdAt,
        Instant updatedAt
) {
    public static InventoryItemResponse from(InventoryItem item) {
        return new InventoryItemResponse(item.getId(), item.getName(), item.getItemType(), item.getCategory(),
                item.getUnit(), item.getPurchaseUnit(), item.getPackSize(), item.getUnitCost(),
                packPrice(item.getUnitCost(), item.getPackSize()), item.isActive(), item.getCreatedAt(), item.getUpdatedAt());
    }

    private static BigDecimal packPrice(BigDecimal unitCost, BigDecimal packSize) {
        return unitCost == null || packSize == null ? null : unitCost.multiply(packSize).setScale(0, RoundingMode.HALF_UP);
    }
}
