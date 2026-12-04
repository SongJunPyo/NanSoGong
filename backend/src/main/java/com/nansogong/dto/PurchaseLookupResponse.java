package com.nansogong.dto;

import com.nansogong.model.PurchaseLookupStatus;
import com.nansogong.model.PurchaseLookupType;

import java.time.OffsetDateTime;
import java.util.List;

/**
 * 발주 제안 상품 확인 결과 (#305) = 실행기 결과 모양 (contracts/executor/README.md 결과).
 * data 는 성공일 때만: LOOKUP_PRODUCT 면 {@link Product}, SEARCH_PRODUCTS 면 {@link Search}. 실패 · 로그인 필요면 null.
 *
 * @param commandId Spring 이 만든 명령 번호 (UUID)
 * @param errorCode NEEDS_AUTH: AUTH_REQUIRED · SESSION_EXPIRED / FAILED: LOOKUP_ERROR · PRODUCT_NOT_FOUND
 */
public record PurchaseLookupResponse(String commandId, Long storeId, PurchaseLookupType type, PurchaseLookupStatus status,
                                     String errorCode, OffsetDateTime finishedAt, Object data) {

    /**
     * 상품 하나. 금액 · 수량은 원 · 개 단위 정수. 도착 예정일(expectedDeliveryDate)은 재고가 있을 때만 있다 (품절이면 null).
     * packQty · packUnit = 상품 1개에 든 양 (예: 10000 · ml). options 가 비면 옵션이 없는 상품이다 (거래처 서버 상품)
     */
    public record Product(String productId, String name, String sellerName, List<Option> options, Long packQty, String packUnit,
                          Long price, Long shippingFee, java.time.LocalDate expectedDeliveryDate, Boolean inStock) {}

    public record Option(String optionId, String optionName) {}

    /** 검색 결과. 0건은 실패가 아니라 빈 목록 */
    public record Search(String keyword, List<Summary> products) {}

    public record Summary(String productId, String name, String sellerName, Long price, Long shippingFee, Boolean inStock) {}
}
