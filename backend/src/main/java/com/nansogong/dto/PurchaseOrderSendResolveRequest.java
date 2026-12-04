package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 결과를 모르는 주문을 사장님이 거래처에 확인한 결과로 끝낸다 (POST …/{purchaseOrderId}/sending/resolution, #408, UF-20)
 *
 * @param ordered          true = 주문이 들어갔다 (발주 REQUESTED), false = 들어가지 않았다 (발주 취소)
 * @param externalOrderRef 거래처 주문번호 (선택, 주문이 들어갔을 때)
 */
public record PurchaseOrderSendResolveRequest(
        @NotNull Boolean ordered,
        @Size(max = 100) String externalOrderRef
) {}
