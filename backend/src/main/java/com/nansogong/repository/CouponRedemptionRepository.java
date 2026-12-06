package com.nansogong.repository;

import com.nansogong.dto.CouponRedemptionRecord;
import com.nansogong.dto.CouponCollectionObservation;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/** 쿠폰 도메인의 사용 장부만 읽고, POS 플러그인 사용 기록(#393)을 남긴다. 판매/연동 표는 직접 조회하지 않는다. */
@Repository
@RequiredArgsConstructor
public class CouponRedemptionRepository {
    private final NamedParameterJdbcTemplate jdbc;
    public static final int MAX_RECORDS = 100_000;
    private static final String COLUMNS = """
        r.coupon_redemption_id,r.coupon_id,r.integration_id,r.pos_coupon_code,r.sales_order_id,r.event_type,
        r.discount_amount,r.order_amount,r.occurred_at,r.received_at,r.original_coupon_redemption_id,
        r.external_event_id LIKE 'plugin-order:%' AS plugin_order
        """;   // plugin-order: = CouponPosPluginService.EVENT_PREFIX (#393)
    private static final RowMapper<CouponRedemptionRecord> MAPPER = (rs, row) -> new CouponRedemptionRecord(
            rs.getLong("coupon_redemption_id"), rs.getLong("coupon_id"), rs.getLong("integration_id"), rs.getString("pos_coupon_code"),
            rs.getObject("sales_order_id", Long.class), rs.getString("event_type"), rs.getBigDecimal("discount_amount"),
            rs.getBigDecimal("order_amount"), rs.getTimestamp("occurred_at").toInstant(), rs.getTimestamp("received_at").toInstant(),
            rs.getObject("original_coupon_redemption_id", Long.class), rs.getBoolean("plugin_order"));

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

    /** 수신 장부의 관측치. 기간은 발생 시각, 마지막 수신 시각은 그 기간의 이벤트에 한정한다. */
    public CouponCollectionObservation observeCollection(Long storeId, Long integrationId, Instant from, Instant to, Instant asOf) {
        return jdbc.queryForObject("""
            SELECT count(*) FILTER (WHERE event_type='USE' AND external_event_id LIKE 'plugin-order:%') AS plugin_uses,
                   count(*) FILTER (WHERE NOT (event_type='USE' AND external_event_id LIKE 'plugin-order:%')) AS other_events,
                   max(received_at) AS last_received_at
            FROM coupon_redemption
            WHERE store_id=:storeId AND integration_id=:integrationId
              AND occurred_at>=:from AND occurred_at<:to AND occurred_at<=:asOf AND received_at<=:asOf
            """, Map.of("storeId", storeId, "integrationId", integrationId,
                    "from", Timestamp.from(from), "to", Timestamp.from(to), "asOf", Timestamp.from(asOf)),
                (rs, row) -> new CouponCollectionObservation(rs.getLong("plugin_uses"), rs.getLong("other_events"),
                        rs.getTimestamp("last_received_at") == null ? null : rs.getTimestamp("last_received_at").toInstant()));
    }

    /**
     * 현재 쿠폰과 모든 이전 버전의 순사용 수 + 유효한 적용 예약을 한 SQL 스냅숏에서 센다.
     * 예약이 사용으로 바뀌는 도중 두 조회 사이에서 한도가 비지 않도록 함께 읽는다.
     * USE 수에서 <b>되돌린 것이 확실한 사용</b>만 한 번씩 뺀다 (CouponUsageCalculator 와 같은 기준):
     * 그 USE 를 가리키는 CANCEL 이 매장 · 연동 · 쿠폰이 같고 할인액 전체(−원 할인액)를 되돌리며, 같은 USE 에 다른 취소 · 환불이 없을 때.
     * 원본 없는 취소 · 금액이 다른 취소 · 부분 환불은 의미가 정해지지 않아 한도를 되살리지 않는다 (#239)
     */
    public long countAllocatedUses(Long storeId, Long couponId, Instant now) {
        return jdbc.queryForObject("""
            WITH RECURSIVE versions AS (
                SELECT coupon_id, parent_coupon_id, store_id, integration_id FROM coupon
                WHERE store_id = :storeId AND coupon_id = :couponId
                UNION
                SELECT p.coupon_id, p.parent_coupon_id, p.store_id, p.integration_id
                FROM coupon p JOIN versions v ON p.coupon_id = v.parent_coupon_id
                    AND p.store_id = v.store_id AND p.integration_id = v.integration_id
            )
            SELECT count(*) FILTER (WHERE u.event_type = 'USE')
                 - count(*) FILTER (WHERE u.event_type = 'USE' AND u.discount_amount > 0
                     AND EXISTS (SELECT 1 FROM coupon_redemption c WHERE c.original_coupon_redemption_id = u.coupon_redemption_id
                                 AND c.event_type = 'CANCEL' AND c.store_id = u.store_id AND c.integration_id = u.integration_id
                                 AND c.coupon_id = u.coupon_id AND c.discount_amount = -u.discount_amount)
                     AND NOT EXISTS (SELECT 1 FROM coupon_redemption x WHERE x.original_coupon_redemption_id = u.coupon_redemption_id
                                     AND NOT (x.event_type = 'CANCEL' AND x.store_id = u.store_id AND x.integration_id = u.integration_id
                                              AND x.coupon_id = u.coupon_id AND x.discount_amount = -u.discount_amount)))
                 + (SELECT count(*) FROM coupon_apply_hold h JOIN versions v
                        ON h.coupon_id = v.coupon_id AND h.store_id = v.store_id AND h.integration_id = v.integration_id
                    WHERE h.used_order_id IS NULL AND h.released_at IS NULL AND h.expires_at > :now)
            FROM coupon_redemption u JOIN versions v
                ON u.coupon_id = v.coupon_id AND u.store_id = v.store_id AND u.integration_id = v.integration_id
            """, Map.of("storeId", storeId, "couponId", couponId, "now", Timestamp.from(now)), Long.class);
    }

    /**
     * POS 플러그인이 만든 쿠폰 할인 주문의 사용 기록 (#393). 같은 연동 · 같은 이벤트 번호는 UNIQUE 라 한 번만 남는다.
     * @return 새로 남겼으면 true, 이미 있으면 false
     */
    public boolean insertUse(Long storeId, Long integrationId, String externalEventId, String posCouponCode, Long couponId,
                             java.math.BigDecimal discountAmount, java.math.BigDecimal orderAmount, Instant occurredAt) {
        Map<String, Object> p = new java.util.HashMap<>();
        p.put("storeId", storeId);
        p.put("integrationId", integrationId);
        p.put("eventId", externalEventId);
        p.put("code", posCouponCode);
        p.put("couponId", couponId);
        p.put("discount", discountAmount);
        p.put("order", orderAmount);
        p.put("at", Timestamp.from(occurredAt));
        return jdbc.update("""
            INSERT INTO coupon_redemption (store_id,integration_id,external_event_id,pos_coupon_code,coupon_id,event_type,
                                           discount_amount,order_amount,occurred_at,received_at)
            VALUES (:storeId,:integrationId,:eventId,:code,:couponId,'USE',:discount,:order,:at,:at)
            ON CONFLICT (integration_id, external_event_id) DO NOTHING
            """, p) == 1;
    }

    /** 같은 외부 사건 ID가 이미 있으면 재전송 내용 검증에 필요한 필드만 반환한다. */
    public Optional<RecordedUse> findUseEvent(Long storeId, Long integrationId, String externalEventId) {
        return jdbc.query("""
            SELECT coupon_id,pos_coupon_code,event_type,discount_amount,order_amount
            FROM coupon_redemption WHERE store_id=:storeId AND integration_id=:integrationId AND external_event_id=:eventId
            """, Map.of("storeId", storeId, "integrationId", integrationId, "eventId", externalEventId),
                (rs, row) -> new RecordedUse(rs.getObject("coupon_id", Long.class), rs.getString("pos_coupon_code"),
                        rs.getString("event_type"), rs.getBigDecimal("discount_amount"), rs.getBigDecimal("order_amount")))
                .stream().findFirst();
    }

    public record RecordedUse(Long couponId, String posCouponCode, String eventType,
                              java.math.BigDecimal discountAmount, java.math.BigDecimal orderAmount) {}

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
