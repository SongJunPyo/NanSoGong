package com.nansogong.model;

/** 품목 부족 기준(발주 검토 기준) 모드 (item.reorder_mode, #327) */
public enum InventoryReorderMode {
    AUTO,     // 매일 산정한 자동 기준 (보호 기간 예상 소모 + 예측 오차 95% 분위수)
    MANUAL    // 사장님이 직접 정한 수량. 매일 산정이 덮어쓰지 않는다
}
