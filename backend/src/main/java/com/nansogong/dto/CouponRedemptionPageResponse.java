package com.nansogong.dto;

import org.springframework.data.domain.Page;
import java.time.Instant;
import java.time.LocalDate;

public record CouponRedemptionPageResponse(Long storeId, Long couponId, LocalDate from, LocalDate to, Instant asOf,
                                          String source, boolean complete, Page<CouponRedemptionRecord> events) {}
