package com.nansogong.model;

/**
 * 발주 필요량을 계산하지 못했거나 그대로 주문할 수 없는 사유 (#222). 한 품목에 여러 개일 수 있다.
 * NOT_INITIALIZED 초기 재고 없음 / CHECK_NEEDED 추정 재고가 0 미만 (실사 먼저) / NO_TARGET 목표 확보 수량 없음
 * → 이 셋은 필요량 · 구매 수량이 null.
 * COVERED_BY_INCOMING 목표보다 모자라지만 입고 예정으로 채워짐 (필요량 0) / NO_PACK_SIZE 포장 규격이 없어 구매 수량을 모름
 * / NO_SUPPLIER 주 거래처 없음
 */
public enum PurchaseNeedReason {
    NOT_INITIALIZED, CHECK_NEEDED, NO_TARGET, COVERED_BY_INCOMING, NO_PACK_SIZE, NO_SUPPLIER
}
