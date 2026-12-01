package com.nansogong.dto;
import java.util.List;
public record ExpenseConfirmationMonthResponse(Long storeId, int year, int month,
        List<ExpenseConfirmationResponse> confirmations) {}
