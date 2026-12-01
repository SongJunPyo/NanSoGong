package com.nansogong.dto;

import com.nansogong.model.CouponPeriodStatus;
import java.util.Map;

/** 승인 쿠폰 행의 정보와 그 쿠폰에 연결된 수신 기록만 제공한다. */
public record CouponPerformanceItem(CouponResponse coupon, Long approvalId, Long integrationId,
                                    CouponPeriodStatus periodStatus, Map<String, Object> conditions,
                                    boolean conditionsReadable, CouponUsageResponse usage) {}
