package com.nansogong.dto;

import org.springframework.data.domain.Page;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/** collections: 이 페이지 쿠폰들의 POS 연동별 사용 기록 수신 상태 (#239), 연동 번호 순. 쿠폰은 integrationId 로 찾는다. */
public record CouponPerformancePageResponse(Long storeId, LocalDate from, LocalDate to, LocalDate today,
                                           Instant asOf, Page<CouponPerformanceItem> coupons,
                                           List<CouponCollectionStatus> collections) {}
