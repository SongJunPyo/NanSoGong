package com.nansogong.model;

/**
 * 발주 제안 작업에 넣지 않은 품목의 사유 (#305).
 * NO_NEED 필요량이 없음 (null 이거나 0, 발주 필요량 사유는 needReasons) / NO_SUPPLIER 주 거래처 없음
 * / MANUAL_SUPPLIER 주 거래처가 단골 가게(MANUAL): 온라인으로 확인할 수 없어 발주 필요 목록 + 직접 발주로 주문한다
 * / JOB_IN_PROGRESS 같은 거래처 추천이 진행 중인데 그 작업에 없는 품목: 끝난 뒤 다시 추천받는다 (진행 중 작업은 jobs 에 created = false 로)
 */
public enum PurchaseSuggestSkipReason {
    NO_NEED, NO_SUPPLIER, MANUAL_SUPPLIER, JOB_IN_PROGRESS
}
