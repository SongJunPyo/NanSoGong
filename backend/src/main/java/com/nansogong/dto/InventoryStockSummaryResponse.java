package com.nansogong.dto;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryReorderMode;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.InventoryStockCountType;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 재고 현황 목록의 품목 한 줄 (구현-3-4, UF-10).
 * estimatedQty 는 실제로 센 수량이 아니라 계산한 값이다: 화면에 '추정' 과 baseAt(최근 실사 · 초기 재고 시각)을 함께 보여 준다.
 * lastChangedAt = 마지막 장부 변동(판매 · 폐기 · 입고 등)이 일어난 시각. 변동이 없으면 null.
 * reorderPoint · targetQty = 발주 검토 기준 · 목표 확보 수량 (아직 산정 전이면 null).
 * incomingQty = 입고 예정 (열린 발주에서 아직 도착하지 않은 양, 관리 단위). 없으면 0. 추정 재고에는 들어 있지 않다 (#222).
 * expectedDepletionDate = 소진 예상일 (한국 날짜, #118): 추정 재고에서 날마다 예상 소모를 빼서 0 이 되는 날. 추정 재고가 0 이하면 오늘.
 *   예상 소모를 모르거나(산정 전 · 산정 실패) 예측 기간(최대 14일) 안에 떨어지지 않으면 null. 입고 예정은 넣지 않는다.
 * reorderMode = 부족 기준 모드 (AUTO 자동 · MANUAL 직접 지정, #327). reorderPoint 는 그 모드의 최종 기준이다.
 * policy = 운영 기준 근거 요약 (산정 전이면 null).
 */
public record InventoryStockSummaryResponse(
        Long itemId,
        String name,
        ItemType itemType,
        String category,
        ItemUnit unit,
        String purchaseUnit,
        BigDecimal packSize,
        boolean active,
        InventoryStockStatus status,
        BigDecimal estimatedQty,
        BigDecimal incomingQty,
        BigDecimal reorderPoint,
        BigDecimal targetQty,
        InventoryStockCountType baseType,
        Instant baseAt,
        Instant lastChangedAt,
        LocalDate expectedDepletionDate,
        InventoryReorderMode reorderMode,
        InventoryPolicySummary policy
) {
    /** 소진 예상일 · 근거 요약 없이 (#118 전 모양. 다른 도메인 테스트가 이 모양으로 만든다) */
    public InventoryStockSummaryResponse(Long itemId, String name, ItemType itemType, String category, ItemUnit unit, String purchaseUnit,
                                         BigDecimal packSize, boolean active, InventoryStockStatus status, BigDecimal estimatedQty,
                                         BigDecimal incomingQty, BigDecimal reorderPoint, BigDecimal targetQty,
                                         InventoryStockCountType baseType, Instant baseAt, Instant lastChangedAt) {
        this(itemId, name, itemType, category, unit, purchaseUnit, packSize, active, status, estimatedQty, incomingQty, reorderPoint,
                targetQty, baseType, baseAt, lastChangedAt, null, InventoryReorderMode.AUTO, null);
    }

    /**
     * @param base                  asOf 시각의 가장 최근 기준점 (없으면 null)
     * @param estimatedQty          추정 재고 = 기준점 + 그 뒤 변동 합 (기준점이 없으면 null, {@link #estimatedQty})
     * @param incomingQty           입고 예정 (없으면 0)
     * @param expectedDepletionDate 소진 예상일 (service 가 계산, 모르면 null)
     */
    public static InventoryStockSummaryResponse of(InventoryItem item, InventoryStockCount base, BigDecimal estimatedQty,
                                                   BigDecimal incomingQty, Instant lastChangedAt, LocalDate expectedDepletionDate) {
        return new InventoryStockSummaryResponse(item.getId(), item.getName(), item.getItemType(), item.getCategory(),
                item.getUnit(), item.getPurchaseUnit(), item.getPackSize(), item.isActive(),
                InventoryStockStatus.of(estimatedQty, item.getReorderPoint()), estimatedQty, incomingQty, item.getReorderPoint(), item.getTargetQty(),
                base == null ? null : base.getCountType(), base == null ? null : base.getCountedAt(), lastChangedAt,
                expectedDepletionDate, item.getReorderMode(), InventoryPolicySummary.from(item.getPolicyBasis()));
    }

    /** 추정 재고: 기준점 수량 + 기준 이후 변동 합. 기준점이 없으면 null (수량을 모른다) */
    public static BigDecimal estimatedQty(InventoryStockCount base, BigDecimal changeSinceBase) {
        return base == null ? null : base.getCountedQty().add(changeSinceBase);
    }
}
