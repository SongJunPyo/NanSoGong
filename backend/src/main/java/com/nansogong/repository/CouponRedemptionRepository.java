package com.nansogong.repository;

import com.nansogong.dto.CouponRedemptionRecord;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;

/** 쿠폰 도메인의 사용 장부만 읽는다. 판매/연동 표는 직접 조회하지 않는다. */
@Repository
@RequiredArgsConstructor
public class CouponRedemptionRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public static final int MAX_RECORDS = 100_000;
    private static final String COLUMNS = """
        r.coupon_redemption_id,r.coupon_id,r.integration_id,r.pos_coupon_code,r.sales_order_id,r.event_type,
        r.discount_amount,r.order_amount,r.occurred_at,r.received_at,r.original_coupon_redemption_id
        """;
    private static final RowMapper<CouponRedemptionRecord> MAPPER = (rs, row) -> new CouponRedemptionRecord(
            rs.getLong("coupon_redemption_id"), rs.getLong("coupon_id"), rs.getLong("integration_id"), rs.getString("pos_coupon_code"),
            rs.getObject("sales_order_id", Long.class), rs.getString("event_type"), rs.getBigDecimal("discount_amount"),
            rs.getBigDecimal("order_amount"), rs.getTimestamp("occurred_at").toInstant(), rs.getTimestamp("received_at").toInstant(),
            rs.getObject("original_coupon_redemption_id", Long.class));

    /** 사용일 코호트 + 그 사용을 되돌린 모든 수신 이벤트. 다른 달의 취소도 원 사용일에 반영한다. */
    public List<CouponRedemptionRecord> cohort(Long storeId, Collection<Long> couponIds, Instant from, Instant to, Instant asOf) {
        if (couponIds.isEmpty()) return List.of();
        Map<String, Object> params = params(storeId, couponIds, from, to, asOf);
        return jdbc.query("SELECT " + COLUMNS + """
            FROM coupon_redemption r WHERE r.store_id=:storeId AND r.coupon_id IN (:couponIds)
            AND r.received_at<=:asOf AND r.occurred_at<=:asOf AND (
              (r.event_type='USE' AND r.occurred_at>=:from AND r.occurred_at<:to)
              OR r.original_coupon_redemption_id IN (
                SELECT u.coupon_redemption_id FROM coupon_redemption u
                WHERE u.store_id=:storeId AND u.coupon_id IN (:couponIds) AND u.event_type='USE'
                AND u.occurred_at>=:from AND u.occurred_at<:to AND u.received_at<=:asOf AND u.occurred_at<=:asOf)
              OR (r.event_type<>'USE' AND r.occurred_at>=:from AND r.occurred_at<:to AND NOT EXISTS (
                SELECT 1 FROM coupon_redemption u WHERE u.coupon_redemption_id=r.original_coupon_redemption_id
                AND u.store_id=r.store_id AND u.coupon_id=r.coupon_id AND u.integration_id=r.integration_id
                AND u.event_type='USE' AND u.received_at<=:asOf)))
            ORDER BY r.coupon_redemption_id LIMIT :limit
            """, params, MAPPER);
    }

    /** 내역은 이벤트 발생일로 페이지를 나눈다. 사용일 코호트 집계 건수와 구분한다. */
    public List<CouponRedemptionRecord> events(Long storeId, Long couponId, Instant from, Instant to, Instant asOf, int limit, long offset) {
        Map<String, Object> params = params(storeId, List.of(couponId), from, to, asOf);
        params.put("limit", limit); params.put("offset", offset);
        return jdbc.query("SELECT " + COLUMNS + " FROM coupon_redemption r " + eventWhere()
                + " ORDER BY r.occurred_at DESC,r.coupon_redemption_id DESC LIMIT :limit OFFSET :offset", params, MAPPER);
    }

    public long countEvents(Long storeId, Long couponId, Instant from, Instant to, Instant asOf) {
        return jdbc.queryForObject("SELECT count(*) FROM coupon_redemption r " + eventWhere(),
                params(storeId, List.of(couponId), from, to, asOf), Long.class);
    }

    private static String eventWhere() {
        return " WHERE r.store_id=:storeId AND r.coupon_id IN (:couponIds) AND r.occurred_at>=:from AND r.occurred_at<:to AND r.occurred_at<=:asOf AND r.received_at<=:asOf";
    }
    private static Map<String, Object> params(Long storeId, Collection<Long> ids, Instant from, Instant to, Instant asOf) {
        Map<String, Object> result = new java.util.HashMap<>(Map.of("storeId", storeId, "couponIds", ids,
                "from", Timestamp.from(from), "to", Timestamp.from(to), "asOf", Timestamp.from(asOf)));
        result.put("limit", MAX_RECORDS + 1);
        return result;
    }
}
