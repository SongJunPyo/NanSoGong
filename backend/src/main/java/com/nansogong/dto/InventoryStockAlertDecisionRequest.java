package com.nansogong.dto;

import com.nansogong.model.SuggestionStatus;
import jakarta.validation.constraints.NotNull;

/**
 * 재고 알림 확인 · 반려 (POST /api/stores/{storeId}/inventory-items/stock-alerts/{suggestionId}/decisions, #404).
 * @param decision ACKNOWLEDGED(확인) · REJECTED(반려). 그 밖의 값은 400
 */
public record InventoryStockAlertDecisionRequest(@NotNull SuggestionStatus decision) {}
