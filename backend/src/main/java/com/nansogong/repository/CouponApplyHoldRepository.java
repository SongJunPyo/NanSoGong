package com.nansogong.repository;

import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Instant;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * 토스 POS 플러그인 쿠폰 적용 예약 (coupon_apply_hold, #393 리뷰). /apply 가 사용 한도 1회분을 잡고 /use · /release 가 끝낸다.
 * 잡힌 것 = used_order_id · released_at 이 비어 있고 expires_at 이 지나지 않은 행. 한도를 볼 때는 쿠폰 행을 먼저 잠근다 (lockCoupon)
 */
@Repository
@RequiredArgsConstructor
public class CouponApplyHoldRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public record Hold(long id, long couponId, BigDecimal discountAmount, String usedOrderId, boolean released) {}

    /** 같은 쿠폰의 한도 확인 · 예약을 한 번에 하나만 (트랜잭션 끝까지) */
    public void lockCoupon(Long couponId) {
        jdbc.queryForList("SELECT coupon_id FROM coupon WHERE coupon_id = :id FOR UPDATE", Map.of("id", couponId), Long.class);
    }

    /** 지금 잡혀 있는 수 (사용 · 풀기 전, 만료 전) */
    public long countActive(Long couponId, Instant now) {
        return jdbc.queryForObject("""
                SELECT count(*) FROM coupon_apply_hold
                WHERE coupon_id = :couponId AND used_order_id IS NULL AND released_at IS NULL AND expires_at > :now
                """, Map.of("couponId", couponId, "now", Timestamp.from(now)), Long.class);
    }

    public long insert(Long storeId, Long integrationId, Long couponId, BigDecimal discountAmount, Instant expiresAt) {
        Map<String, Object> p = new HashMap<>();
        p.put("storeId", storeId);
        p.put("integrationId", integrationId);
        p.put("couponId", couponId);
        p.put("discount", discountAmount);
        p.put("expiresAt", Timestamp.from(expiresAt));
        return jdbc.queryForObject("""
                INSERT INTO coupon_apply_hold (store_id, integration_id, coupon_id, discount_amount, expires_at)
                VALUES (:storeId, :integrationId, :couponId, :discount, :expiresAt) RETURNING coupon_apply_hold_id
                """, p, Long.class);
    }

    /** 이 연동이 잡은 예약 하나를 잠근다. 다른 매장 · 연동의 예약이면 빈 값 */
    public Optional<Hold> lock(Long holdId, Long storeId, Long integrationId) {
        return jdbc.query("""
                SELECT coupon_apply_hold_id, coupon_id, discount_amount, used_order_id, released_at IS NOT NULL AS released
                FROM coupon_apply_hold WHERE coupon_apply_hold_id = :id AND store_id = :storeId AND integration_id = :integrationId
                FOR UPDATE
                """, Map.of("id", holdId, "storeId", storeId, "integrationId", integrationId),
                (rs, row) -> new Hold(rs.getLong(1), rs.getLong(2), rs.getBigDecimal(3), rs.getString(4), rs.getBoolean(5))).stream().findFirst();
    }

    public void markUsed(long holdId, String orderId) {
        jdbc.update("UPDATE coupon_apply_hold SET used_order_id = :orderId WHERE coupon_apply_hold_id = :id",
                Map.of("id", holdId, "orderId", orderId));
    }

    public void release(long holdId, Instant now) {
        jdbc.update("UPDATE coupon_apply_hold SET released_at = :now WHERE coupon_apply_hold_id = :id",
                Map.of("id", holdId, "now", Timestamp.from(now)));
    }
}
