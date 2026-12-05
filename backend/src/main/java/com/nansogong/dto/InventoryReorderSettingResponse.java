package com.nansogong.dto;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryReorderMode;
import com.nansogong.model.ItemUnit;

import java.math.BigDecimal;

/**
 * 품목 부족 기준(발주 검토 기준) 설정 (#327). 수량은 모두 관리 단위(unit)다.
 *
 * @param mode               AUTO 자동 · MANUAL 직접 지정
 * @param bufferDays         여유 일수 (0 ~ 7)
 * @param manualReorderPoint 직접 지정 수량. AUTO 면 null
 * @param expectedDailyUse   하루 예상 사용량 (판매 기록 7일 미만 품목의 자동 기준에 쓴다). 없으면 null
 * @param orderCycleDays     주문 주기 (일, 1 ~ 7). 목표 확보 수량 = 배송 기간 + 이 값 일 치
 * @param autoReorderPoint   매일 산정한 자동 기준 (못 정했으면 null). 직접 지정 중에도 갱신된다
 * @param reorderPoint       지금 판정에 쓰는 최종 기준 (재고 현황 · 홈 · 부족 알림 · 발주 검토가 같은 값을 쓴다). null 이면 기준 산정 전
 * @param purchaseUnit       구매 단위 표시명 · packSize 구매 단위 1개 = 관리 단위 몇 개 (화면 입력 환산용, 없으면 null)
 * @param active             사용 중인 품목인가 (사용 중지 품목은 저장할 수 없다)
 * @param policy             자동 기준의 근거 (산정 전이면 null)
 */
public record InventoryReorderSettingResponse(
        Long itemId,
        InventoryReorderMode mode,
        int bufferDays,
        BigDecimal manualReorderPoint,
        BigDecimal expectedDailyUse,
        int orderCycleDays,
        BigDecimal autoReorderPoint,
        BigDecimal reorderPoint,
        ItemUnit unit,
        String purchaseUnit,
        BigDecimal packSize,
        boolean active,
        InventoryPolicySummary policy
) {
    public static InventoryReorderSettingResponse of(InventoryItem item) {
        InventoryPolicySummary policy = InventoryPolicySummary.from(item.getPolicyBasis());
        return new InventoryReorderSettingResponse(item.getId(), item.getReorderMode(), item.getReorderBufferDays(),
                item.getManualReorderPoint(), item.getExpectedDailyUse(), item.getOrderCycleDays(), policy == null ? null : policy.autoReorderPoint(), item.getReorderPoint(),
                item.getUnit(), item.getPurchaseUnit(), item.getPackSize(), item.isActive(), policy);
    }
}
