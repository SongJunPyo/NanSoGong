package com.nansogong.service;

import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.model.PurchaseLookupStatus;

import java.time.OffsetDateTime;

/**
 * 이 작업에서 Spring 이 처리한 상품 하나의 마지막 조회 결과 (#305). 검증이 계획 줄 · 대안 사유를 이것과 대조한다.
 * 실패 · 로그인 필요도 남긴다 (대안 사유 PRODUCT_NOT_FOUND 확인에 쓴다). product 는 성공일 때만 있다.
 */
public record PurchaseProductCheck(PurchaseLookupStatus status, String errorCode, OffsetDateTime finishedAt,
                                   PurchaseLookupResponse.Product product) {

    /** 조회에 성공했고 재고가 있음 (주문할 수 있는 상품) */
    boolean orderable() {
        return status == PurchaseLookupStatus.SUCCEEDED && product != null && Boolean.TRUE.equals(product.inStock());
    }

    /** 품절이 확인됨 (조회 성공 + 재고 없음) */
    boolean outOfStock() {
        return status == PurchaseLookupStatus.SUCCEEDED && product != null && Boolean.FALSE.equals(product.inStock());
    }

    /** 상품 없음 · 거래 중단이 확인됨 */
    boolean notFound() {
        return status == PurchaseLookupStatus.FAILED && "PRODUCT_NOT_FOUND".equals(errorCode);
    }
}
