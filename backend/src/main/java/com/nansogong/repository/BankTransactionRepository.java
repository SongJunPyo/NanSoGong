package com.nansogong.repository;

import com.nansogong.model.BankTransaction;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.Collection;
import java.util.List;

public interface BankTransactionRepository extends JpaRepository<BankTransaction, Long> {

    /** 계좌들의 [from, to) 거래 (거래 내역 목록) */
    Page<BankTransaction> findByStoreIdAndBankAccountIdInAndTxnAtGreaterThanEqualAndTxnAtLessThan(
            Long storeId, Collection<Long> bankAccountIds, Instant from, Instant to, Pageable pageable);

    /**
     * 조회에 넣기로 한 계좌의 [from, to) 거래를 한국 시간 날짜별로 더한다. 거래가 없는 날은 행이 없다.
     * 날짜는 to_char 문자열(YYYY-MM-DD)로 받는다: DB 날짜 타입이 Java 쪽에서 어떤 클래스로 올지 신경 쓰지 않게.
     */
    @Query(value = """
            SELECT to_char(t.txn_at AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD')        AS "day",
                   COALESCE(SUM(t.amount) FILTER (WHERE t.direction = 'IN'), 0)  AS "inAmount",
                   COALESCE(SUM(t.amount) FILTER (WHERE t.direction = 'OUT'), 0) AS "outAmount"
            FROM bank_transaction t
            JOIN bank_account a ON a.bank_account_id = t.bank_account_id
            WHERE t.store_id = :storeId
              AND a.is_included
              AND t.txn_at >= :from AND t.txn_at < :to
            GROUP BY 1
            """, nativeQuery = true)
    List<DailyAmount> sumByKoreanDate(@Param("storeId") Long storeId, @Param("from") Instant from, @Param("to") Instant to);

    /**
     * 조회에 넣기로 한 계좌의 가장 이른 거래 날짜 (한국 시간 YYYY-MM-DD). 거래가 없으면 null.
     * 입출금 조회의 "받은 범위" 시작으로 쓴다 (그 전은 수집 시작 전이라 0 이 아니라 받지 못한 날).
     */
    @Query(value = """
            SELECT to_char(min(t.txn_at) AT TIME ZONE 'Asia/Seoul', 'YYYY-MM-DD')
            FROM bank_transaction t
            JOIN bank_account a ON a.bank_account_id = t.bank_account_id
            WHERE t.store_id = :storeId
              AND a.is_included
            """, nativeQuery = true)
    String findFirstKoreanDate(@Param("storeId") Long storeId);

    /** sumByKoreanDate 한 줄 */
    interface DailyAmount {
        String getDay();
        BigDecimal getInAmount();
        BigDecimal getOutAmount();
    }
}
