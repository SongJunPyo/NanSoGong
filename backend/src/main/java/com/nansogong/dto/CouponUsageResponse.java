package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.List;

/**
 * 모든 수치는 수신 기록 한정이다. complete=false를 전체 사용량/실제 POS 검증 완료로 표시하지 않는다.
 * 사용 기록 수신 상태는 여기 두지 않고 응답의 collection(s)로 본다 (#420).
 */
public record CouponUsageResponse(String scope, String status, String provenance,
                                  boolean complete, boolean realPosVerified, long recordedUseEvents, long recordedReversalEvents,
                                  Long useCount, BigDecimal discountAmount, BigDecimal appliedSales,
                                  Long issuedCount, BigDecimal usageRate, BigDecimal conversionRate,
                                  Instant lastReceivedAt, List<String> missingReasons) {}
