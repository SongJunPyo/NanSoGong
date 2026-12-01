package com.nansogong.dto;

import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseNeedReason;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.service.PurchaseNeedCalculator;

import java.math.BigDecimal;
import java.util.List;

/**
 * 발주 필요 품목 한 줄 (#222, 구현-3-3 발주 수량). 수량은 관리 단위(unit), 구매 수량만 구매 단위(purchaseUnit) 정수.
 * needQty = targetQty − estimatedQty − incomingQty (0 아래면 0). orderQty = ⌈needQty ÷ packSize⌉.
 * overdueIncomingQty = incomingQty 가운데 도착 예정일이 지난 양 (없으면 0). 0 보다 크면 reasons 에 INCOMING_OVERDUE.
 * 계산할 수 없으면 needQty · orderQty 가 null 이고 reasons 에 사유가 있다. 주 거래처가 없으면 거래처 칸이 모두 null.
 * 저장하지 않고 요청 때 계산한다.
 */
public record PurchaseNeedResponse(
        Long itemId,
        String name,
        ItemUnit unit,
        String purchaseUnit,
        BigDecimal packSize,
        InventoryStockStatus status,
        BigDecimal estimatedQty,
        BigDecimal incomingQty,
        BigDecimal overdueIncomingQty,
        BigDecimal reorderPoint,
        BigDecimal targetQty,
        BigDecimal needQty,
        BigDecimal orderQty,
        Long supplierId,
        String supplierName,
        PurchaseOrderChannel orderChannel,
        Integer leadTimeDays,
        List<PurchaseNeedReason> reasons
) {
    /** supplier 는 주 거래처 (없으면 null), overdueIncomingQty 는 도착 예정일이 지난 입고 예정 (없으면 0) */
    public static PurchaseNeedResponse of(InventoryStockSummaryResponse stock, BigDecimal overdueIncomingQty,
                                          PurchaseSupplierResponse supplier, PurchaseNeedCalculator.Result result) {
        return new PurchaseNeedResponse(stock.itemId(), stock.name(), stock.unit(), stock.purchaseUnit(), stock.packSize(),
                stock.status(), stock.estimatedQty(), stock.incomingQty(), overdueIncomingQty, stock.reorderPoint(), stock.targetQty(),
                result.needQty(), result.orderQty(),
                supplier == null ? null : supplier.id(),
                supplier == null ? null : supplier.name(),
                supplier == null ? null : supplier.orderChannel(),
                supplier == null ? null : supplier.leadTimeDays(),
                result.reasons());
    }
}
