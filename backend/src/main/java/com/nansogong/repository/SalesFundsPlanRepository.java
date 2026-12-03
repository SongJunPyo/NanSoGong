package com.nansogong.repository;

import com.nansogong.dto.SalesFundsPlanResponse.Settlement;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.stereotype.Repository;
import java.time.LocalDate;
import java.util.List;

/** 정산 예상일·예상액이 실제로 저장된 미입금 승인 결제만 읽는다. 배달앱 정산을 임의 생성하지 않는다. */
@Repository
@RequiredArgsConstructor
public class SalesFundsPlanRepository {
    private final JdbcTemplate jdbc;

    public List<Settlement> settlements(Long storeId, LocalDate from, LocalDate to) {
        return jdbc.query("""
            SELECT p.expected_deposit_date AS day,
                   CASE WHEN p.card_company IS NOT NULL AND trim(p.card_company) <> '' THEN p.card_company
                        WHEN p.method = 'CARD' THEN '카드 정산'
                        WHEN p.method = 'EASY_PAY' THEN '간편결제 정산' ELSE '기타 정산' END AS channel,
                   SUM(p.expected_deposit_amount) AS amount, COUNT(*) AS count
            FROM sales_payment p JOIN sales_order o
              ON o.sales_order_id = p.sales_order_id AND o.store_id = p.store_id
            WHERE p.store_id = ? AND p.status = 'APPROVED' AND p.method <> 'CASH'
              AND p.bank_transaction_id IS NULL AND p.match_status = 'PENDING'
              AND p.expected_deposit_date BETWEEN ? AND ? AND p.expected_deposit_amount >= 0
            GROUP BY 1, 2 ORDER BY 1, 2
            """, (rs, row) -> new Settlement(rs.getDate("day").toLocalDate(), rs.getString("channel"),
                    rs.getBigDecimal("amount"), rs.getLong("count")), storeId, from, to);
    }

    public long missingSchedules(Long storeId, LocalDate since) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM sales_payment p JOIN sales_order o
              ON o.sales_order_id = p.sales_order_id AND o.store_id = p.store_id
            WHERE p.store_id = ? AND p.status = 'APPROVED' AND p.method <> 'CASH'
              AND p.bank_transaction_id IS NULL AND p.match_status = 'PENDING'
              AND o.business_date >= ?
              AND (p.expected_deposit_date IS NULL OR p.expected_deposit_amount IS NULL OR p.expected_deposit_amount < 0)
            """, Long.class, storeId, since);
    }

    public List<LocalDate> recordedSalesDays(Long storeId, LocalDate from, LocalDate to) {
        return jdbc.query("SELECT DISTINCT business_date FROM sales_order WHERE store_id = ? AND business_date BETWEEN ? AND ?",
                (rs, row) -> rs.getDate(1).toLocalDate(), storeId, from, to);
    }
}
