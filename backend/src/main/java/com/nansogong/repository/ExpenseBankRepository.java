package com.nansogong.repository;

import com.nansogong.dto.ExpenseBankTransactionResponse;
import com.nansogong.model.BankTransactionCategory;
import com.nansogong.model.BankTransactionCategorySource;
import com.nansogong.model.BankTransactionDirection;
import lombok.RequiredArgsConstructor;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.jdbc.core.RowMapper;
import org.springframework.jdbc.core.namedparam.NamedParameterJdbcTemplate;
import org.springframework.stereotype.Repository;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.*;

/** 5-3의 은행 거래 확인용 저장소. 기존 입출금 조회/Entity는 변경하지 않는다. */
@Repository
@RequiredArgsConstructor
public class ExpenseBankRepository {
    private final JdbcTemplate jdbc;
    private final NamedParameterJdbcTemplate namedJdbc;
    private static final String SELECT = """
        SELECT b.bank_transaction_id, b.txn_at, b.txn_time_precision, b.amount, b.description,
               b.category, b.category_source, b.purchase_order_id, b.direction,
               e.expense_id AS linked_expense_id
        FROM bank_transaction b
        JOIN bank_account a ON a.bank_account_id = b.bank_account_id AND a.store_id = b.store_id
        LEFT JOIN expense e ON e.bank_transaction_id = b.bank_transaction_id AND e.store_id = b.store_id
        WHERE b.store_id = ?
        """;
    private static final RowMapper<BankRecord> MAPPER = (rs, row) -> new BankRecord(
            rs.getLong("bank_transaction_id"), rs.getTimestamp("txn_at").toInstant(), rs.getString("txn_time_precision"),
            rs.getBigDecimal("amount"), rs.getString("description"), BankTransactionCategory.valueOf(rs.getString("category")),
            BankTransactionCategorySource.valueOf(rs.getString("category_source")), rs.getObject("purchase_order_id", Long.class),
            BankTransactionDirection.valueOf(rs.getString("direction")), rs.getObject("linked_expense_id", Long.class));

    public Optional<BankRecord> find(Long storeId, Long id, boolean lock) {
        return jdbc.query(SELECT + " AND b.bank_transaction_id = ? AND (a.is_included OR e.expense_id IS NOT NULL)" + (lock ? " FOR UPDATE OF b" : ""), MAPPER, storeId, id).stream().findFirst();
    }

    public List<BankRecord> list(Long storeId, Instant from, Instant to, int limit, long offset) {
        return jdbc.query(SELECT + " AND a.is_included AND b.direction = ? AND b.txn_at >= ? AND b.txn_at < ? ORDER BY b.txn_at DESC, b.bank_transaction_id DESC LIMIT ? OFFSET ?",
                MAPPER, storeId, BankTransactionDirection.OUT.name(), java.sql.Timestamp.from(from), java.sql.Timestamp.from(to), limit, offset);
    }

    public long count(Long storeId, Instant from, Instant to) {
        return jdbc.queryForObject("""
            SELECT count(*) FROM bank_transaction b JOIN bank_account a ON a.bank_account_id=b.bank_account_id AND a.store_id=b.store_id
            WHERE b.store_id=? AND a.is_included AND b.direction=? AND b.txn_at >= ? AND b.txn_at < ?
            """, Long.class, storeId, BankTransactionDirection.OUT.name(), java.sql.Timestamp.from(from), java.sql.Timestamp.from(to));
    }

    public Map<Long, LocalDate> dates(Long storeId, Collection<Long> ids) {
        if (ids.isEmpty()) return Map.of();
        Map<Long, LocalDate> result = new HashMap<>();
        namedJdbc.query("""
            SELECT bank_transaction_id, (txn_at AT TIME ZONE 'Asia/Seoul')::date AS day
            FROM bank_transaction WHERE store_id=:storeId AND bank_transaction_id IN (:ids)
            """, Map.of("storeId", storeId, "ids", ids), rs -> {
                result.put(rs.getLong("bank_transaction_id"), rs.getDate("day").toLocalDate());
            });
        return result;
    }

    public void classify(Long storeId, Long id, BankTransactionCategory category) {
        jdbc.update("UPDATE bank_transaction SET category=?, category_source=?, updated_at=now() WHERE store_id=? AND bank_transaction_id=?",
                category.name(), BankTransactionCategorySource.OWNER.name(), storeId, id);
    }

    public record BankRecord(Long id, Instant at, String precision, BigDecimal amount, String description,
                             BankTransactionCategory category, BankTransactionCategorySource categorySource,
                             Long purchaseOrderId, BankTransactionDirection direction, Long expenseId) {
        public LocalDate date() { return LocalDate.ofInstant(at, java.time.ZoneId.of("Asia/Seoul")); }
        public ExpenseBankTransactionResponse response() {
            return new ExpenseBankTransactionResponse(id, date(), at, precision, amount, description, category, categorySource, expenseId);
        }
    }
}
