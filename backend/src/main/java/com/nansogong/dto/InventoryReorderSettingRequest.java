package com.nansogong.dto;

import com.nansogong.model.InventoryReorderMode;
import jakarta.validation.constraints.Digits;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.Min;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.PositiveOrZero;

import java.math.BigDecimal;

/**
 * 품목 부족 기준(발주 검토 기준) 설정 저장 (#327). 통째로 바꾼다 (PUT).
 * 모드와 수량의 짝은 서비스가 확인한다: MANUAL 이면 수량 필수, AUTO 면 수량을 보내지 않는다 (어기면 400).
 *
 * @param mode               AUTO = 매일 산정한 자동 기준, MANUAL = 직접 지정
 * @param bufferDays         자동 산정 보호 기간의 여유 일수 (배송 기간 + 이 값). 0 ~ 7. 직접 지정 중에도 저장해 두고 자동으로 돌아가면 쓴다
 * @param manualReorderPoint 직접 지정 수량 (관리 단위). 화면이 구매 단위(팩)로 받으면 관리 단위로 바꿔 보낸다 (예: 우유 5팩 → 5000)
 * @param expectedDailyUse   하루 예상 사용량 (관리 단위, 0 보다 크다). 판매 기록이 7일 미만인 품목의 자동 기준에 쓴다. null 이면 지운다
 * @param orderCycleDays     주문 주기 (일, 1 ~ 7). 목표 확보 수량 = 배송 기간 + 이 값 일 치. 직접 지정 중에도 쓴다 (목표는 모드와 관계없이 계산한다).
 *                           null 이면 지금 값을 그대로 둔다 (이 칸을 모르는 예전 화면 · 호출도 그대로 동작하게)
 */
public record InventoryReorderSettingRequest(
        @NotNull InventoryReorderMode mode,
        @NotNull @Min(0) @Max(7) Integer bufferDays,
        @PositiveOrZero @Digits(integer = 16, fraction = 3) BigDecimal manualReorderPoint,
        @Positive @Digits(integer = 16, fraction = 3) BigDecimal expectedDailyUse,
        @Min(1) @Max(7) Integer orderCycleDays
) {
}
