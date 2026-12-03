package com.nansogong.dto;

import jakarta.validation.constraints.Size;

/**
 * 발주 취소 요청 (#244). 잘못 등록한 직접 발주 · 전송 전 발주를 기록에서 끝낸다 (실제 거래처 주문 취소가 아니다).
 *
 * @param reason 취소 이유 (선택, 240자). 줄마다 close_reason 에 "발주 취소: {이유}" 로 남는다 (칸이 255자라 앞말 길이를 뺐다)
 */
public record PurchaseOrderCancelRequest(
        @Size(max = 240) String reason
) {}
