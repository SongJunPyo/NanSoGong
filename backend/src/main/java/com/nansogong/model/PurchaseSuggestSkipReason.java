package com.nansogong.model;

/**
 * 발주 제안 작업에 넣지 않은 품목의 사유 (#305 · #463).
 * NO_NEED 필요량이 없음 (null 이거나 0, 발주 필요량 사유는 needReasons) / NO_SUPPLIER 주 거래처 없음
 * / MANUAL_SUPPLIER 주 거래처가 단골 가게(MANUAL): 온라인으로 확인할 수 없어 발주 필요 목록 + 직접 발주로 주문한다 (단골 가게 제안은 #423)
 */
public enum PurchaseSuggestSkipReason {
    NO_NEED, NO_SUPPLIER, MANUAL_SUPPLIER
}
