package com.nansogong.dto;

import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Positive;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 발주 제안 시작 (#305). 본문이 없거나 itemIds 가 비면 발주 필요 목록에서 필요량이 있는 품목 전부.
 * 재고 부족 알림의 "발주 검토"는 그 품목 하나만 보낸다.
 */
public record PurchaseSuggestStartRequest(@Size(max = 100) List<@NotNull @Positive Long> itemIds) {
}
