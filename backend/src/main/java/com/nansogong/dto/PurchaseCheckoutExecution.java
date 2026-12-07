package com.nansogong.dto;

import com.nansogong.model.ExecutionStatus;

import java.time.Instant;
import java.util.Map;

/**
 * 쇼핑몰 주문서 만들기 실행 하나 (#408, execution · PURCHASE_CHECKOUT). 발주 쪽(PurchaseCheckoutService)이 읽는다.
 *
 * @param requestBody    CREATE_CHECKOUT payload + memberId(누른 사장님) + mallKey
 * @param runtimeContext { commands[명령 기록], payment{ state, … } }
 * @param resultSummary  주문서 (실행기 결과 data). 만들기 전 · 실패면 null
 * @param errorMsg       사장님 안내 (실패 이유 · 재연결 안내)
 */
public record PurchaseCheckoutExecution(Long executionId, Long storeId, Long purchaseOrderId, ExecutionStatus status,
                                        Map<String, Object> requestBody, Map<String, Object> runtimeContext,
                                        Map<String, Object> resultSummary, String errorMsg, Instant createdAt) {
}
