package com.nansogong.repository;

import com.nansogong.model.*;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ExpenseRepository extends JpaRepository<Expense, Long> {
    Optional<Expense> findByIdAndStoreId(Long id, Long storeId);
    Optional<Expense> findByStoreIdAndRequestKey(Long storeId, String requestKey);
    Optional<Expense> findByStoreIdAndBankTransactionId(Long storeId, Long bankId);

    List<Expense> findByStoreIdAndReplacesExpenseIdOrderByIdAsc(Long storeId, Long expenseId);

    /** 생성 전에도 잠글 수 있다. 모든 비용 변경·확인은 같은 매장 잠금을 먼저 획득한다. */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(139, hashtext(CAST(:storeId AS text)))", nativeQuery = true)
    Integer lockStore(@Param("storeId") Long storeId);

    @Query("""
        select e from Expense e where e.storeId = :storeId and e.periodStart <= :to and e.periodEnd >= :from
          and (:category is null or e.category = :category) and (:status is null or e.status = :status)
        """)
    Page<Expense> findPeriod(@Param("storeId") Long storeId, @Param("from") LocalDate from,
                            @Param("to") LocalDate to, @Param("category") ExpenseCategory category,
                            @Param("status") ExpenseStatus status, Pageable pageable);

    @Query("""
        select e from Expense e where e.storeId = :storeId and e.status = 'APPLIED'
          and e.category = :category and e.amount = :amount and e.id <> :exceptId
          order by e.id
        """)
    List<Expense> findPossibleDuplicates(@Param("storeId") Long storeId, @Param("category") ExpenseCategory category,
                                        @Param("amount") BigDecimal amount, @Param("exceptId") Long exceptId);

    @Query("""
        select e from Expense e where e.storeId = :storeId and e.status = 'APPLIED'
          and e.periodStart <= :to and e.periodEnd >= :from order by e.periodStart, e.id
        """)
    List<Expense> findAppliedPeriod(@Param("storeId") Long storeId, @Param("from") LocalDate from, @Param("to") LocalDate to);

    boolean existsByStoreIdAndCategoryAndStatusAndAmountGreaterThanAndPeriodStartLessThanEqualAndPeriodEndGreaterThanEqual(
            Long storeId, ExpenseCategory category, ExpenseStatus status, BigDecimal amount, LocalDate to, LocalDate from);

    /** 매장 비용이 마지막으로 바뀐 시각 (#247 매출 분석 자료 기준 시각). 기간 · 상태와 상관없이 매장 전체를 본다. 비용이 없으면 null */
    @Query("select max(e.updatedAt) from Expense e where e.storeId = :storeId")
    Instant findLastChangedAt(@Param("storeId") Long storeId);
}
