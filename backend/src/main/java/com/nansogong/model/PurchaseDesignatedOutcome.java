package com.nansogong.model;

/**
 * 발주 계획의 지정 상품 확인 결과 (designated.outcome, #463 · contracts/purchase-suggest). Python 이 주 거래처의 지정 상품을 확인한 결과다.
 * OK 지정 상품을 쓸 수 있음 → 후보는 지정 상품 하나
 * / OUT_OF_STOCK · PRODUCT_NOT_FOUND · PRICE_LIMIT_EXCEEDED · ARRIVAL_TOO_LATE · NO_DESIGNATED_PRODUCT 확인된 대안 사유 → 후보는 대안 (같은 이름의 {@link PurchaseAlternativeReason})
 * / DESIGNATED_URL_ONLY 주소만 있는 지정 상품 · UNIT_UNKNOWN 포장 단위를 바꿀 수 없음 · OPTION_UNKNOWN 살 옵션을 정할 수 없음
 *   · PRODUCT_DATA_INVALID 조회 결과를 계획에 쓸 수 없음 → 후보를 만들지 않는다 (Python 은 계획을 보내지 않는다)
 * / MANUAL_SUPPLIER 단골 가게 "대안 탐색" (#423): 지정 상품 조회 없이 제휴몰 후보만 → 대안 사유 OWNER_REQUESTED. 대안 탐색 작업에서만 받는다
 */
public enum PurchaseDesignatedOutcome {
    OK, OUT_OF_STOCK, PRODUCT_NOT_FOUND, PRICE_LIMIT_EXCEEDED, ARRIVAL_TOO_LATE, NO_DESIGNATED_PRODUCT,
    DESIGNATED_URL_ONLY, UNIT_UNKNOWN, OPTION_UNKNOWN, PRODUCT_DATA_INVALID, MANUAL_SUPPLIER;

    /** 이 결과에 맞는 대안 사유. 대안을 찾을 결과가 아니면 null (OK 포함) */
    public PurchaseAlternativeReason alternativeReason() {
        return switch (this) {
            case OUT_OF_STOCK -> PurchaseAlternativeReason.OUT_OF_STOCK;
            case PRODUCT_NOT_FOUND -> PurchaseAlternativeReason.PRODUCT_NOT_FOUND;
            case PRICE_LIMIT_EXCEEDED -> PurchaseAlternativeReason.PRICE_LIMIT_EXCEEDED;
            case ARRIVAL_TOO_LATE -> PurchaseAlternativeReason.ARRIVAL_TOO_LATE;
            case NO_DESIGNATED_PRODUCT -> PurchaseAlternativeReason.NO_DESIGNATED_PRODUCT;
            default -> null;
        };
    }
}
