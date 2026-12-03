package com.nansogong.dto;

/** 매장의 POS 연동 하나 (정기 작업이 연동마다 돌 때) */
public record PosIntegrationRef(Long storeId, Long integrationId) {
}
