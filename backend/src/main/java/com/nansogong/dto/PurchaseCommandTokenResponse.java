package com.nansogong.dto;

import java.time.Instant;
import java.util.Map;
import java.util.UUID;

/**
 * AI 워커가 받는 명령 토큰 (#408, contracts/purchase-execute/token.response.json).
 * 워커는 토큰을 메모리에만 두고 체크포인트 · 그래프 상태 · 추적에 넣지 않는다.
 *
 * @param expiresAt 토큰 만료 = 명령 expiresAt + 10분 (PurchaseCommandTokenService.GRACE)
 * @param command   실행기에 보낸 명령 본문 그대로 (담을 상품 · 옵션 이름 · 수량)
 */
public record PurchaseCommandTokenResponse(UUID commandId, String commandToken, Instant expiresAt, Map<String, Object> command) {
    @Override
    public String toString() {
        return "PurchaseCommandTokenResponse[commandId=" + commandId + ", redacted]";
    }
}
