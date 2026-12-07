package com.nansogong.dto;

import java.time.Instant;
import java.util.UUID;

/**
 * 명령 전용 토큰이 허락하는 범위 (#465, #457 결정 8): 그 명령 · 그 매장 · 그 쇼핑몰만.
 * @param executionId      주문서 실행 번호 (#408, 조회 명령은 null)
 * @param commandExpiresAt 명령 expiresAt (mall-session 이 실행기에 돌려준다)
 */
public record PurchaseCommandTokenClaims(UUID commandId, Long storeId, String mallKey, String commandType, Long executionId,
                                         Instant commandExpiresAt) {}
