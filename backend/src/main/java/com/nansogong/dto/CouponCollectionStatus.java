package com.nansogong.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 쿠폰 사용 장부의 관측 범위. 판매 수집 완료일과 독립적이다.
 * status=UNAVAILABLE 은 상태 조회 자체가 실패한 것이라 출처·건수·마지막 수신 시각을 모른다 (null).
 */
public record CouponCollectionStatus(Long storeId, Long integrationId, LocalDate from, LocalDate to,
                                     boolean useSupported, boolean cancelSupported, boolean refundSupported,
                                     String status, String provenance, boolean complete, boolean realPosVerified,
                                     Instant receivedFrom, Instant syncedUntil, Instant lastReceivedAt,
                                     Long recordedPluginUses, Long otherRecordedEvents, List<String> missingReasons) {

    /** 상태 조회가 실패했을 때. 미수신(NOT_RECEIVED)이나 0건으로 읽히지 않게 수치는 비운다 (#420). */
    public static CouponCollectionStatus unavailable(Long storeId, Long integrationId, LocalDate from, LocalDate to) {
        return new CouponCollectionStatus(storeId, integrationId, from, to, true, false, false,
                "UNAVAILABLE", null, false, false, null, null, null, null, null,
                List.of("COLLECTION_STATUS_UNAVAILABLE"));
    }
}
