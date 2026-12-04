package com.nansogong.dto;

import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrder;
import com.nansogong.model.SalesOrderItem;
import com.nansogong.model.SalesOrderItemOption;
import com.nansogong.model.SalesOrderType;

import java.time.Instant;
import java.util.List;

/**
 * 재고 차감(InventoryDeductService.deductForSale)에 넘기는 판매 항목 1줄 (SalesService.getItemForDeduct).
 * 재고 쪽은 판매 Entity · Repository 를 직접 쓰지 않고 이 값만 쓴다.
 *
 * @param integrationId     주문을 수집한 POS 연동. resolve(storeId, integrationId, …) 에 넘긴다
 * @param posMenuCode       POS 메뉴 코드 원문 (resolve 입력)
 * @param menuId            저장할 때 resolve 로 찾은 앱 메뉴. 매핑을 고친 뒤라면 resolve 를 다시 부르는 게 맞다
 * @param options           옵션들 (code · qty 는 메뉴 1개당, menuId 는 저장 당시 resolve 결과)
 * @param quantity          판매 수량
 * @param canceledQuantity  지금까지 누적 취소 수량
 * @param orderedAt         판매 시각. usageOf(…, at) 에 넘겨 그때 레시피로 계산한다
 * @param canceledAt        주문의 마지막 취소 시각 (취소가 없으면 null). 취소 환원의 발생 시각으로 쓴다
 * @param orderType         이 항목의 주문 유형 (항목에 없으면 주문의 유형). usageOf 에 넘겨 매장 · 포장 전용 레시피 줄을 고른다 (#358)
 */
public record SalesDeductTarget(
        Long salesOrderItemId,
        Long storeId,
        Long integrationId,
        String posMenuCode,
        Long menuId,
        List<SalesOrderItemOption> options,
        int quantity,
        int canceledQuantity,
        Instant orderedAt,
        Instant canceledAt,
        SalesOrderType orderType,
        SalesDeductStatus deductStatus
) {
    public static SalesDeductTarget of(SalesOrderItem item, SalesOrder order) {
        return new SalesDeductTarget(item.getId(), item.getStoreId(), order.getIntegrationId(), item.getPosMenuCode(),
                item.getMenuId(), List.copyOf(item.getOptions()), item.getQuantity(), item.getCanceledQuantity(),
                order.getOrderedAt(), order.getCanceledAt(),
                item.getOrderType() != null ? item.getOrderType() : order.getOrderType(), item.getDeductStatus());
    }

    /** 차감할 수량 = 판매 − 취소 (domain.md 판매 → 재고 차감 5) */
    public int deductQuantity() {
        return quantity - canceledQuantity;
    }
}
