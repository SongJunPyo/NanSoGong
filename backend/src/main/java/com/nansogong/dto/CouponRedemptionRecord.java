package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;

/** 저장된 POS 이벤트. 외부 이벤트/주문 식별자와 인증 정보는 응답에 포함하지 않는다. */
public record CouponRedemptionRecord(Long redemptionId, Long couponId, Long integrationId, String posCouponCode,
                                     Long salesOrderId, String eventType, BigDecimal discountAmount, BigDecimal orderAmount,
                                     Instant occurredAt, Instant receivedAt, Long originalRedemptionId) {}
