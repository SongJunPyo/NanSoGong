package com.nansogong.service;

import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.PurchaseNeedReason;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.util.ArrayList;
import java.util.List;

/**
 * 발주 필요량 계산 (구현-3-3 발주 수량, #222). DB · 다른 서비스를 쓰지 않는 계산만 둔다. 수량은 관리 단위.
 * <pre>
 *   필요량   = 목표 확보 수량 − 추정 재고 − 입고 예정 (0 아래면 0)
 *   구매 수량 = ⌈필요량 ÷ 품목 포장 규격⌉ (구매 단위 정수)
 * </pre>
 * 초기 재고가 없거나(NOT_INITIALIZED) 추정 재고가 0 미만(CHECK_NEEDED)이거나 목표가 없으면(NO_TARGET) 0 으로 계산하지 않고
 * 필요량 · 구매 수량을 비운 채 사유를 돌려준다 (domain.md 발주 · 구매 1).
 * 도착 예정일이 지난 입고 예정도 입고 예정에 넣어 계산한다 (실제로 오고 있을 수 있다). 대신 INCOMING_OVERDUE 로 알려 준다.
 */
public final class PurchaseNeedCalculator {

    private static final int QTY_SCALE = 3;   // 관리 단위 수량 DECIMAL(19,3)

    private PurchaseNeedCalculator() {
    }

    /**
     * @param needQty  필요량 (관리 단위). 계산할 수 없으면 null
     * @param orderQty 구매 수량 (구매 단위 정수). 필요량이 없거나 포장 규격을 모르면 null
     */
    public record Result(BigDecimal needQty, BigDecimal orderQty, List<PurchaseNeedReason> reasons) {
    }

    /**
     * @param status      재고 상태 (재고 현황과 같은 계산)
     * @param estimated   추정 재고 (초기 재고가 없으면 null)
     * @param incoming    입고 예정 (없으면 0)
     * @param overdue     입고 예정 가운데 도착 예정일이 지난 양 (없으면 0 · null)
     * @param target      목표 확보 수량 (없으면 null)
     * @param packSize    구매 단위 1개 = 관리 단위 얼마 (없으면 null)
     * @param hasSupplier 주 거래처가 있는지
     */
    public static Result calculate(InventoryStockStatus status, BigDecimal estimated, BigDecimal incoming, BigDecimal overdue,
                                   BigDecimal target, BigDecimal packSize, boolean hasSupplier) {
        List<PurchaseNeedReason> reasons = new ArrayList<>();
        BigDecimal need = null;
        BigDecimal order = null;
        if (status == InventoryStockStatus.NOT_INITIALIZED || estimated == null) {
            reasons.add(PurchaseNeedReason.NOT_INITIALIZED);
        } else if (status == InventoryStockStatus.CHECK_NEEDED || estimated.signum() < 0) {
            reasons.add(PurchaseNeedReason.CHECK_NEEDED);
        } else if (target == null) {
            reasons.add(PurchaseNeedReason.NO_TARGET);
        } else {
            BigDecimal incomingQty = incoming == null ? BigDecimal.ZERO : incoming;
            BigDecimal shortBeforeIncoming = target.subtract(estimated);
            need = shortBeforeIncoming.subtract(incomingQty).max(BigDecimal.ZERO).setScale(QTY_SCALE, RoundingMode.HALF_UP);
            if (need.signum() == 0 && shortBeforeIncoming.signum() > 0) {
                reasons.add(PurchaseNeedReason.COVERED_BY_INCOMING);
            }
            if (need.signum() == 0) {
                order = BigDecimal.ZERO;
            } else if (packSize == null || packSize.signum() <= 0) {
                reasons.add(PurchaseNeedReason.NO_PACK_SIZE);
            } else {
                order = need.divide(packSize, 0, RoundingMode.CEILING);
            }
        }
        if (overdue != null && overdue.signum() > 0) {
            reasons.add(PurchaseNeedReason.INCOMING_OVERDUE);
        }
        if (!hasSupplier) {
            reasons.add(PurchaseNeedReason.NO_SUPPLIER);
        }
        return new Result(need, order, List.copyOf(reasons));
    }
}
