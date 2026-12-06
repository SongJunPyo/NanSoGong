package com.nansogong.dto;

import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 발주 신청 = 품목 단위 발주 제안 시작 (#305 · #463). 품목마다 작업 하나다.
 * 재고 부족 알림의 "발주 신청"은 그 품목 하나만 보낸다. 같은 품목을 두 번 넣으면 한 번으로 본다
 */
public record PurchaseSuggestStartRequest(@NotEmpty @Size(max = 20) List<@NotNull @Positive Long> itemIds) {
}
