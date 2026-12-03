package com.nansogong.model;

/**
 * 상품 확인 결과 상태 (#305). 실행기 결과 상태와 같다 (contracts/executor, 조회에는 UNKNOWN 이 없다).
 * SUCCEEDED 처리 완료 (품절도 성공 + inStock false) / NEEDS_AUTH 로그인 필요 (거래 불가가 아니다) / FAILED 조회 못 함
 */
public enum PurchaseLookupStatus {
    SUCCEEDED, NEEDS_AUTH, FAILED
}
