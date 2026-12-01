package com.nansogong.dto;

import org.springframework.data.domain.Page;
import java.time.Instant;
import java.time.LocalDate;

public record CouponPerformancePageResponse(Long storeId, LocalDate from, LocalDate to, LocalDate today,
                                           Instant asOf, Page<CouponPerformanceItem> coupons) {}
