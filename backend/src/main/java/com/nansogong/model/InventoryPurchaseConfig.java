package com.nansogong.model;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;

import java.math.BigDecimal;
import java.util.List;

/**
 * 품목의 주 거래처 구매 설정 (item.purchase_config JSONB, #189). JSON 키는 이 record 이름 그대로 camelCase.
 * 지금은 저장 · 조회만 한다. 발주 제안(P3) · 실행(P5)이 주 거래처 지정 상품 확인 · 대안 허용 판단에 쓴다.
 * 포장 규격은 여기 두지 않는다: 구매 수량 계산은 품목의 pack_size 만 쓴다 (포장 규격을 두 곳에 두지 않으려고).
 * 모르는 키는 읽을 때 버린다: 예전 모양(데모 데이터의 maxUnitCost · compareBy 등)이 남아 있어도 품목을 읽는 모든 API 가 깨지지 않게.
 * 이 API 로 다시 저장하면 지금 모양만 남는다.
 *
 * @param productRef               주 거래처의 지정 상품 코드. 예) P-1001
 * @param productUrl               지정 상품 주소 (http · https)
 * @param optionId                 지정 상품의 옵션
 * @param searchKeyword            지정 상품이 없거나 쓸 수 없을 때 쇼핑몰에서 찾을 검색어. 비우면 품목명으로 찾는다. 예) 서울우유 1L
 * @param maxUnitPrice             관리 단위 1당 최대 가격 (원, 소수 넷째 자리까지). 예) 우유 1ml 당 3원
 * @param allowedPriceIncreaseRate 허용 가격 상승률 (0 ~ 1). 예) 0.1 = 10% 까지
 * @param substitutes              대체 허용 조건. null 이면 정하지 않음
 */
@JsonIgnoreProperties(ignoreUnknown = true)
public record InventoryPurchaseConfig(
        String productRef,
        String productUrl,
        String optionId,
        String searchKeyword,
        BigDecimal maxUnitPrice,
        BigDecimal allowedPriceIncreaseRate,
        Substitutes substitutes
) {
    /**
     * 대체 상품으로 허용하는 조건. 각 목록이 null 이면 그 조건은 정하지 않음.
     * 예) 우유: 규격 ["1L"] · 보관 [REFRIGERATED] = 냉장 우유 1L 만 대체 허용
     */
    @JsonIgnoreProperties(ignoreUnknown = true)
    public record Substitutes(List<String> brands, List<String> specs, List<StorageType> storageTypes) {
    }

    /** 보관 방식: 상온 · 냉장 · 냉동 */
    public enum StorageType {
        ROOM, REFRIGERATED, FROZEN
    }

    /** 지정 상품(코드 · 주소 · 옵션) 중 하나라도 있는지. 있으면 주 거래처가 있어야 한다 */
    public boolean hasProduct() {
        return productRef != null || productUrl != null || optionId != null;
    }
}
