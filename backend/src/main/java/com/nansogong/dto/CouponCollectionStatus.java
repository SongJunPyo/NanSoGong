package com.nansogong.dto;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** 쿠폰 사용 장부의 관측 범위. 판매 수집 완료일과 독립적이다. */
public record CouponCollectionStatus(Long storeId, Long integrationId, LocalDate from, LocalDate to,
                                     boolean useSupported, boolean cancelSupported, boolean refundSupported,
                                     String status, String provenance, boolean complete, boolean realPosVerified,
                                     Instant receivedFrom, Instant syncedUntil, Instant lastReceivedAt,
                                     long recordedPluginUses, long otherRecordedEvents, List<String> missingReasons) {}
