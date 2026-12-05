package com.nansogong.service;

import com.nansogong.dto.*;
import com.nansogong.exception.CouponException;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponPeriodStatus;
import com.nansogong.repository.CouponRepository;
import com.nansogong.repository.CouponRedemptionRepository;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.domain.*;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.core.NestedExceptionUtils;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Isolation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.*;
import java.time.temporal.ChronoUnit;
import java.util.*;
import java.util.stream.Collectors;

/**
 * 승인 쿠폰과 수신 장부의 조회만 한다. POS 수집·승인·등록·운영 종료·AI 해석은 수행하지 않는다.
 * 사용·성과 수치는 한 REPEATABLE_READ 스냅숏에서 읽고, 연동별 수집 상태는 그 트랜잭션이 끝난 뒤 따로 읽는다 (#420).
 * 상태 조회가 실패해도 rollback-only 로 수치 응답까지 깨지지 않게 하려는 것이다.
 */
@Service
public class CouponPerformanceService {
    private static final Logger log = LoggerFactory.getLogger(CouponPerformanceService.class);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private final StoreService stores;
    private final CouponRepository coupons;
    private final CouponRedemptionRepository redemptions;
    private final CouponUsageCalculator calculator;
    private final SalesSummaryService sales;
    private final IntegrationCouponCollectionService collection;
    private final JsonMapper json;
    private final TransactionTemplate snapshot;
    private final Clock clock;

    @Autowired
    public CouponPerformanceService(StoreService stores, CouponRepository coupons, CouponRedemptionRepository redemptions,
                                    CouponUsageCalculator calculator, SalesSummaryService sales,
                                    IntegrationCouponCollectionService collection, JsonMapper json,
                                    PlatformTransactionManager transactions) {
        this(stores, coupons, redemptions, calculator, sales, collection, json, transactions, Clock.systemUTC());
    }

    CouponPerformanceService(StoreService stores, CouponRepository coupons, CouponRedemptionRepository redemptions,
                             CouponUsageCalculator calculator, SalesSummaryService sales,
                             IntegrationCouponCollectionService collection, JsonMapper json,
                             PlatformTransactionManager transactions, Clock clock) {
        this.stores = stores; this.coupons = coupons; this.redemptions = redemptions;
        this.calculator = calculator; this.sales = sales; this.collection = collection; this.json = json; this.clock = clock;
        this.snapshot = new TransactionTemplate(transactions);
        this.snapshot.setReadOnly(true);
        this.snapshot.setIsolationLevel(TransactionDefinition.ISOLATION_REPEATABLE_READ);
    }

    public CouponPerformancePageResponse list(Long memberId, Long storeId, LocalDate from, LocalDate to,
                                              CouponPeriodStatus status, int page, int size) {
        CouponPerformancePageResponse data = snapshot.execute(tx -> {
            stores.checkOwner(memberId, storeId);
            validate(from, to); Pageable pageable = page(page, size);
            Instant asOf = Instant.now(clock); LocalDate today = LocalDate.ofInstant(asOf, KST);
            Page<Coupon> rows = coupons.findForPerformance(storeId, from, to, today, status == null ? "ALL" : status.name(), pageable);
            Map<Long, List<CouponRedemptionRecord>> records = records(storeId, rows.getContent(), from, to, asOf).stream()
                    .collect(Collectors.groupingBy(CouponRedemptionRecord::couponId));
            return new CouponPerformancePageResponse(storeId, from, to, today, asOf,
                    rows.map(c -> item(c, today, records.getOrDefault(c.getId(), List.of()))), List.of());
        });
        List<CouponCollectionStatus> collections = data.coupons().getContent().stream().map(CouponPerformanceItem::integrationId)
                .distinct().sorted().map(id -> collectionStatus(storeId, id, from, to)).toList();
        return new CouponPerformancePageResponse(data.storeId(), from, to, data.today(), data.asOf(), data.coupons(), collections);
    }

    public CouponPerformanceResponse performance(Long memberId, Long storeId, Long couponId, LocalDate from, LocalDate to) {
        CouponPerformanceResponse result = snapshot.execute(tx -> {
            stores.checkOwner(memberId, storeId); validate(from, to);
            Coupon coupon = require(storeId, couponId); Instant asOf = Instant.now(clock);
            LocalDate today = LocalDate.ofInstant(asOf, KST);
            return new CouponPerformanceResponse(storeId, from, to, asOf,
                    item(coupon, today, records(storeId, List.of(coupon), from, to, asOf)), null,
                    comparison(memberId, storeId, coupon, from, to, today));
        });
        return new CouponPerformanceResponse(result.storeId(), from, to, result.asOf(), result.item(),
                collectionStatus(storeId, result.item().integrationId(), from, to), result.comparison());
    }

    /** 트랜잭션 밖에서 부른다. 실패하면 그 연동만 UNAVAILABLE 로 두고 사용·성과 수치는 그대로 낸다. */
    private CouponCollectionStatus collectionStatus(Long storeId, Long integrationId, LocalDate from, LocalDate to) {
        try {
            return collection.status(storeId, integrationId, from, to);
        } catch (RuntimeException e) {
            // 모든 실패를 UNAVAILABLE 로 바꾸므로 코드 버그를 찾을 수 있게 원인 종류와 위치를 남긴다. 원문 메시지는 남기지 않는다.
            Throwable cause = NestedExceptionUtils.getMostSpecificCause(e);
            log.warn("쿠폰 사용 수집 상태 조회 실패 storeId={} integrationId={} error={} cause={} at={}", storeId, integrationId,
                    e.getClass().getName(), cause.getClass().getName(), cause.getStackTrace().length > 0 ? cause.getStackTrace()[0] : "unknown");
            return CouponCollectionStatus.unavailable(storeId, integrationId, from, to);
        }
    }

    @Transactional(readOnly = true, isolation = Isolation.REPEATABLE_READ)
    public CouponRedemptionPageResponse events(Long memberId, Long storeId, Long couponId, LocalDate from, LocalDate to, int page, int size) {
        stores.checkOwner(memberId, storeId); validate(from, to);
        Pageable pageable = page(page, size).withSort(Sort.by(Sort.Order.desc("occurredAt"), Sort.Order.desc("redemptionId")));
        require(storeId, couponId); Instant asOf = Instant.now(clock);
        Instant start = from.atStartOfDay(KST).toInstant(), end = to.plusDays(1).atStartOfDay(KST).toInstant();
        List<CouponRedemptionRecord> values = redemptions.events(storeId, couponId, start, end, asOf, size, pageable.getOffset());
        return new CouponRedemptionPageResponse(storeId, couponId, from, to, asOf, "STORED_POS_EVENTS", false,
                new PageImpl<>(values, pageable, redemptions.countEvents(storeId, couponId, start, end, asOf)));
    }

    private List<CouponRedemptionRecord> records(Long storeId, List<Coupon> values, LocalDate from, LocalDate to, Instant asOf) {
        List<CouponRedemptionRecord> records = redemptions.cohort(storeId, values.stream().map(Coupon::getId).toList(),
                from.atStartOfDay(KST).toInstant(), to.plusDays(1).atStartOfDay(KST).toInstant(), asOf);
        if (records.size() > CouponRedemptionRepository.MAX_RECORDS) throw new CouponException(HttpStatus.SERVICE_UNAVAILABLE,
                "COUPON_USAGE_RECORD_LIMIT", "사용 기록이 많아요. 조회 기간이나 한 페이지의 쿠폰 수를 줄여 주세요");
        return records;
    }

    private CouponPerformanceItem item(Coupon c, LocalDate today, List<CouponRedemptionRecord> records) {
        Map<String, Object> conditions = Map.of(); boolean readable = false;
        try {
            var tree = json.readTree(c.getConditions());
            if (tree.isObject()) { conditions = json.convertValue(tree, new tools.jackson.core.type.TypeReference<>() {}); readable = true; }
        } catch (RuntimeException ignored) { /* 예전 조건은 수치나 권한 판단에 쓰지 않는다. */ }
        CouponPeriodStatus status = !c.isActive() ? CouponPeriodStatus.valueOf(c.getManagementStatus()) : c.getValidFrom().isAfter(today) ? CouponPeriodStatus.UPCOMING
                : c.getValidTo().isBefore(today) ? CouponPeriodStatus.ENDED : CouponPeriodStatus.RUNNING;
        return new CouponPerformanceItem(CouponResponse.from(c), c.getApprovalId(), c.getIntegrationId(), status,
                conditions, readable, calculator.calculate(c, records));
    }

    private CouponPerformanceResponse.Comparison comparison(Long memberId, Long storeId, Coupon coupon, LocalDate from, LocalDate to, LocalDate today) {
        List<String> limitations = new ArrayList<>(List.of("OBSERVATION_NOT_CAUSAL", "STORE_SALES_NOT_TARGET_MENU_ONLY", "ALL_HOURS_NOT_COUPON_TIME_ONLY"));
        LocalDate start = from.isAfter(coupon.getValidFrom()) ? from : coupon.getValidFrom();
        LocalDate effectiveTo = coupon.getStoppedAt() == null ? coupon.getValidTo() : LocalDate.ofInstant(coupon.getStoppedAt(), KST).isBefore(coupon.getValidTo()) ? LocalDate.ofInstant(coupon.getStoppedAt(), KST) : coupon.getValidTo();
        LocalDate end = to.isBefore(effectiveTo) ? to : effectiveTo;
        LocalDate yesterday = today.minusDays(1);
        if (end.isAfter(yesterday)) {
            end = yesterday;
            limitations.add("TODAY_AND_FUTURE_EXCLUDED");
        }
        if (start.isAfter(end)) return unavailableComparison(limitations, "NO_OPERATING_DAYS_IN_RANGE");
        int days = Math.toIntExact(ChronoUnit.DAYS.between(start, end) + 1);
        LocalDate beforeEnd = coupon.getValidFrom().minusDays(1), beforeStart = beforeEnd.minusDays(days - 1L);
        if (beforeStart.getYear() < 1) return unavailableComparison(limitations, "COMPARISON_DATE_OUT_OF_RANGE");
        // 쿠폰 운영일이 비교 기준에 섞이지 않도록 쿠폰 시작 직전 기간으로 고정한다.
        if (start.isAfter(coupon.getValidFrom())) limitations.add("NON_ADJACENT_BASELINE");
        CouponPerformanceResponse.Window before = window(memberId, storeId, beforeStart, beforeEnd, today);
        CouponPerformanceResponse.Window during = window(memberId, storeId, start, end, today);
        boolean comparable = before.complete() && during.complete() && !during.inProgress();
        if (!before.complete() || !during.complete()) limitations.add("SALES_NOT_FULLY_RECEIVED");
        if (during.inProgress()) limitations.add("PERIOD_IN_PROGRESS");
        return new CouponPerformanceResponse.Comparison("STORE_BUSINESS_DATE_EQUAL_CALENDAR_DAYS", comparable, before, during,
                comparable ? change(during.salesAmount(), before.salesAmount()) : null,
                comparable ? change(BigDecimal.valueOf(during.orderCount()), BigDecimal.valueOf(before.orderCount())) : null,
                List.copyOf(limitations));
    }

    private CouponPerformanceResponse.Window window(Long memberId, Long storeId, LocalDate from, LocalDate to, LocalDate today) {
        SalesSummaryResponse data = sales.getSummary(memberId, storeId, from, to, SalesGroupBy.DAY, null, null);
        int days = Math.toIntExact(ChronoUnit.DAYS.between(from, to) + 1);
        long received = data.trend().stream().filter(b -> b.salesAmount() != null && b.orderCount() != null).count();
        return new CouponPerformanceResponse.Window(from, to, days, received, received == days, !to.isBefore(today),
                data.totals().orderCount(), data.totals().salesAmount());
    }

    private static CouponPerformanceResponse.Comparison unavailableComparison(List<String> limitations, String reason) {
        limitations.add(reason);
        return new CouponPerformanceResponse.Comparison("STORE_BUSINESS_DATE_EQUAL_CALENDAR_DAYS", false, null, null, null, null, List.copyOf(limitations));
    }
    private static SalesSummaryResponse.Change change(BigDecimal current, BigDecimal previous) {
        BigDecimal amount = current.subtract(previous);
        return new SalesSummaryResponse.Change(amount, previous.signum() == 0 ? null : amount.multiply(BigDecimal.valueOf(100)).divide(previous, 1, RoundingMode.HALF_UP));
    }
    private Coupon require(Long storeId, Long id) {
        return coupons.findByIdAndStoreId(id, storeId).orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
    }
    private static void validate(LocalDate from, LocalDate to) {
        if (from == null || to == null || from.getYear() < 1 || to.getYear() > 9999 || from.isAfter(to) || ChronoUnit.DAYS.between(from, to) >= 366)
            throw new CouponException(HttpStatus.BAD_REQUEST, "COUPON_INVALID_REQUEST", "조회 기간은 0001~9999년의 올바른 날짜로, 시작일부터 종료일까지 최대 366일로 선택해 주세요");
    }
    private static PageRequest page(int page, int size) {
        if (page < 0 || size < 1 || size > 100) throw new CouponException(HttpStatus.BAD_REQUEST, "COUPON_INVALID_REQUEST", "페이지는 0 이상, 한 번에 1~100개로 조회해 주세요");
        return PageRequest.of(page, size, Sort.by(Sort.Order.desc("validFrom"), Sort.Order.desc("id")));
    }
}
