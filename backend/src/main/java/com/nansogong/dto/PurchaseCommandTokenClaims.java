package com.nansogong.dto;

import java.util.UUID;

/** 명령 전용 토큰이 허락하는 범위 (#465, #457 결정 8): 그 명령 · 그 매장 · 그 쇼핑몰만 */
public record PurchaseCommandTokenClaims(UUID commandId, Long storeId, String mallKey, String commandType) {}
