package com.nansogong.dto;

import com.fasterxml.jackson.annotation.JsonIgnore;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 저장된 POS 이벤트. 외부 이벤트/주문 식별자와 인증 정보는 응답에 포함하지 않는다.
 *
 * @param pluginOrder 토스 POS 플러그인이 만든 쿠폰 할인 주문의 사용 기록(external_event_id = plugin-order:{토스 주문 ID}, #393).
 *                    토스 주문 하나에 한 번만 남아(UNIQUE) 판매 주문이 아직 연결되지 않아도 주문이 정해진 사용이다. 응답에는 넣지 않는다
 */
public record CouponRedemptionRecord(Long redemptionId, Long couponId, Long integrationId, String posCouponCode,
                                     Long salesOrderId, String eventType, BigDecimal discountAmount, BigDecimal orderAmount,
                                     Instant occurredAt, Instant receivedAt, Long originalRedemptionId,
                                     @JsonIgnore boolean pluginOrder) {}
