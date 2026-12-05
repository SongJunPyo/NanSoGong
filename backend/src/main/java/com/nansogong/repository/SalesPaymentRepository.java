package com.nansogong.repository;

import com.nansogong.dto.PosPayment;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.sql.Timestamp;
import java.time.Instant;
import java.util.Collection;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;

/**
 * POS 결제 기록 (sales_payment, #449). 토스 주문 수집 · 결제 웹훅이 채운다. 같은 결제(주문 + 결제 ID)는 한 행만 둔다.
 */
@Repository
@RequiredArgsConstructor
public class SalesPaymentRepository {

    private final NamedParameterJdbcTemplate jdbc;

    public record OrderRef(long salesOrderId, long storeId) {}

    /** 이 연동이 받은 주문 하나. 없으면 빈 값 */
    public Optional<OrderRef> findOrder(Long integrationId, String externalOrderId) {
        return jdbc.query("""
                SELECT sales_order_id, store_id FROM sales_order
                WHERE integration_id = :integrationId AND external_order_id = :orderId
                """, Map.of("integrationId", integrationId, "orderId", externalOrderId),
                (rs, row) -> new OrderRef(rs.getLong(1), rs.getLong(2))).stream().findFirst();
    }

    /**
     * 결제를 토스에 다시 물어야 하는 주문번호: 저장된 주문 중 결제 기록이 하나도 없거나,
     * 주문은 취소됐는데 아직 승인 상태로 남은 결제가 있는 것, 또는 완료 주문.
     * 완료 주문은 같은 금액으로 결제 수단만 바뀌어도 합계로는 알 수 없어 재수집 때 다시 확인한다.
     * 저장되지 않은 주문은 빼고 돌려준다.
     */
    public List<String> ordersNeedingPayments(Long integrationId, Collection<String> externalOrderIds) {
        if (externalOrderIds.isEmpty()) return List.of();
        return jdbc.queryForList("""
                SELECT so.external_order_id FROM sales_order so
                WHERE so.integration_id = :integrationId AND so.external_order_id IN (:orderIds)
                  AND (NOT EXISTS (SELECT 1 FROM sales_payment p WHERE p.sales_order_id = so.sales_order_id)
                       OR (so.status <> 'COMPLETED' AND EXISTS (SELECT 1 FROM sales_payment p
                           WHERE p.sales_order_id = so.sales_order_id AND p.status = 'APPROVED'))
                       OR so.status = 'COMPLETED')
                """, Map.of("integrationId", integrationId, "orderIds", externalOrderIds), String.class);
    }

    /** 결제 기록을 넣거나, 이미 있으면 상태 · 금액 · 시각을 새 값으로 바꾼다 */
    public void upsert(OrderRef order, PosPayment payment) {
        Map<String, Object> p = new HashMap<>();
        p.put("storeId", order.storeId());
        p.put("orderId", order.salesOrderId());
        p.put("paymentId", payment.externalPaymentId());
        p.put("method", payment.method());
        p.put("cardCompany", payment.cardCompany());
        p.put("amount", payment.amount());
        p.put("approvedAt", ts(payment.approvedAt()));
        p.put("status", payment.status());
        p.put("canceledAt", ts(payment.canceledAt()));
        jdbc.update("""
                INSERT INTO sales_payment (store_id, sales_order_id, external_payment_id, method, card_company, amount,
                                           approved_at, status, canceled_at)
                VALUES (:storeId, :orderId, :paymentId, :method, :cardCompany, :amount, :approvedAt, :status, :canceledAt)
                ON CONFLICT (sales_order_id, external_payment_id) DO UPDATE
                SET method = EXCLUDED.method, card_company = COALESCE(EXCLUDED.card_company, sales_payment.card_company),
                    amount = EXCLUDED.amount, approved_at = EXCLUDED.approved_at, status = EXCLUDED.status,
                    canceled_at = EXCLUDED.canceled_at, updated_at = now()
                WHERE (sales_payment.method, sales_payment.amount, sales_payment.approved_at, sales_payment.status,
                       sales_payment.canceled_at)
                      IS DISTINCT FROM (EXCLUDED.method, EXCLUDED.amount, EXCLUDED.approved_at, EXCLUDED.status,
                                        EXCLUDED.canceled_at)
                   OR (EXCLUDED.card_company IS NOT NULL AND sales_payment.card_company IS DISTINCT FROM EXCLUDED.card_company)
                """, p);
    }

    private static Timestamp ts(Instant at) {
        return at == null ? null : Timestamp.from(at);
    }
}
