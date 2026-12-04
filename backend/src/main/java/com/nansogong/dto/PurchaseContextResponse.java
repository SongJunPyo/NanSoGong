package com.nansogong.dto;

import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseNeedReason;
import com.nansogong.model.PurchaseOrderChannel;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;

/**
 * 발주 제안 맥락 (#305). 예시: contracts/purchase-suggest/context.response.json
 * 필요량 칸은 발주 필요량(PurchaseNeedResponse)과 같은 이름 · 같은 계산이다. 계산하지 못한 값은 null (0 이 아니다).
 *
 * @param baseDate 기준 날짜 (한국 날짜)
 */
public record PurchaseContextResponse(LocalDate baseDate, Supplier supplier, List<Item> items) {

    /** 이 작업의 거래처. 연락처(개인 번호일 수 있다) · 출처 · 시각은 넣지 않는다 */
    public record Supplier(Long supplierId, String name, PurchaseOrderChannel orderChannel, Integer leadTimeDays) {}

    /**
     * @param neededBy       이 날까지 도착해야 하는 날. 지금은 항상 null (소진 예상일은 #118 2단계) → 도착일 검사를 하지 않는다
     * @param purchaseConfig 품목 구매 설정. 없으면 null
     */
    public record Item(Long itemId, String name, ItemUnit unit, String purchaseUnit, BigDecimal packSize,
                       BigDecimal estimatedQty, BigDecimal incomingQty, BigDecimal targetQty, BigDecimal needQty, BigDecimal orderQty,
                       List<PurchaseNeedReason> reasons, LocalDate neededBy, InventoryPurchaseConfig purchaseConfig) {

        public static Item of(PurchaseNeedResponse need, InventoryPurchaseConfig config) {
            return new Item(need.itemId(), need.name(), need.unit(), need.purchaseUnit(), need.packSize(),
                    need.estimatedQty(), need.incomingQty(), need.targetQty(), need.needQty(), need.orderQty(),
                    need.reasons(), null, config);
        }
    }
}
