package com.nansogong.dto;

import com.nansogong.model.PurchaseOrderChannel;
import jakarta.validation.constraints.Max;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.PositiveOrZero;
import jakarta.validation.constraints.Size;

/**
 * 거래처 수정 요청 (#189). 보낸 값으로 통째로 바꾼다 (PUT): 비운 칸(contact · leadTimeDays)은 지워진다.
 * 다른 거래처와 같은 이름으로 바꾸면 409. 칸의 뜻은 {@link PurchaseSupplierCreateRequest} 와 같다.
 */
public record PurchaseSupplierUpdateRequest(
        @NotBlank @Size(max = 100) String name,
        @NotNull PurchaseOrderChannel orderChannel,
        @Size(max = 255) String contact,
        @PositiveOrZero @Max(365) Integer leadTimeDays,
        @Size(max = 50) String mallKey
) {}
