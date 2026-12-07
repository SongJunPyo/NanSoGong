package com.nansogong.dto;

import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.PurchaseOrderStatus;

import java.time.Instant;
import java.util.Map;

/**
 * 승인 발주 보내기 상태 (GET /api/stores/{storeId}/purchase-orders/{purchaseOrderId}/sending, #408)
 *
 * @param sendStatus      보내기 실행 상태: PENDING 보내기 전 · RUNNING 보내는 중 · SUCCEEDED 접수 · PARTIALLY_SUCCEEDED 일부 접수 · FAILED 보내지 않음 ·
 *                        CHECKING 결과 확인 중 · MANUALLY_CLOSED 사장님이 결과를 정함
 * @param message         실패 · 확인 필요 안내 (사장님에게 보여 줄 문장). 없으면 null
 * @param checkCount      결과를 모를 때 거래처에 조회한 횟수
 * @param retryable       다시 보내기(retries)를 할 수 있는지 (다시 보내 볼 만한 실패)
 * @param needsOwnerCheck 자동 확인을 다 했는데도 결과를 몰라 사장님이 결과를 정해야 하는지 (resolution · rechecks)
 * @param scopeCheck      보내기 직전 승인 범위 대조 { checkedAt, valid, issues[{ code, itemId, sku, message }] }. 아직 없으면 null
 * @param result          거래처 접수 결과 { acceptedSkus, rejected[{ sku, reason }] }. 아직 없으면 null
 */
public record PurchaseOrderSendResponse(
        Long purchaseOrderId,
        PurchaseOrderStatus orderStatus,
        ExecutionStatus sendStatus,
        String message,
        String externalOrderRef,
        Instant executedAt,
        Instant lastCheckedAt,
        int checkCount,
        boolean retryable,
        boolean needsOwnerCheck,
        Map<String, Object> scopeCheck,
        Map<String, Object> result
) {}
