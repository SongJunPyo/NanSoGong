package com.nansogong.dto;

import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchaseSupplier;
import com.nansogong.model.PurchaseSupplierSource;

import java.time.Instant;

/** 거래처 하나 (#189). leadTimeDays 가 null 이면 배송 기간을 모른다 (0일이 아니다) */
public record PurchaseSupplierResponse(
        Long id,
        String name,
        PurchaseSupplierSource source,
        PurchaseOrderChannel orderChannel,
        String contact,
        Integer leadTimeDays,
        Instant createdAt,
        Instant updatedAt
) {
    public static PurchaseSupplierResponse from(PurchaseSupplier supplier) {
        return new PurchaseSupplierResponse(supplier.getId(), supplier.getName(), supplier.getSource(), supplier.getOrderChannel(),
                supplier.getContact(), supplier.getLeadTimeDays(), supplier.getCreatedAt(), supplier.getUpdatedAt());
    }
}
