package com.nansogong.dto;

import com.nansogong.model.ExpenseStatus;
import jakarta.validation.constraints.NotNull;

/** APPLIED는 별개 비용으로 확인, EXCLUDED는 합계에서 제외. DUPLICATE_CANDIDATE는 서버가 정한다. */
public record ExpenseStatusRequest(@NotNull ExpenseStatus status) {}
