package com.nansogong.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;

/**
 * 발주 줄 잔량 닫기 요청 (#244). 남은 수량을 더 받지 않는다.
 *
 * @param reason 닫는 이유 (필수, 255자). 화면 선택지 예: 품절 · 거래처 사정 · 다른 곳에서 샀음 · 기타(직접 입력)
 */
public record PurchaseOrderLineCloseRequest(
        @NotBlank @Size(max = 255) String reason
) {}
