package com.nansogong.dto;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.PurchaseOrderChannel;

/**
 * 품목 구매 설정 (#189). 주 거래처가 없으면 거래처 칸은 모두 null.
 * leadTimeDays 가 null 이면 그 거래처의 배송 기간을 모른다 (0일이 아니다).
 */
public record InventoryPurchaseSettingResponse(
        Long itemId,
        Long defaultSupplierId,
        String supplierName,
        PurchaseOrderChannel orderChannel,
        Integer leadTimeDays,
        InventoryPurchaseConfig purchaseConfig
) {
    /** supplier 는 주 거래처 정보 (없거나 찾지 못했으면 null) */
    public static InventoryPurchaseSettingResponse of(InventoryItem item, PurchaseSupplierResponse supplier) {
        return new InventoryPurchaseSettingResponse(item.getId(), item.getDefaultSupplierId(),
                supplier == null ? null : supplier.name(),
                supplier == null ? null : supplier.orderChannel(),
                supplier == null ? null : supplier.leadTimeDays(),
                item.getPurchaseConfig());
    }
}
