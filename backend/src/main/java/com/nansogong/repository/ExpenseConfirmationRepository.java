package com.nansogong.repository;

import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseConfirmation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

public interface ExpenseConfirmationRepository extends JpaRepository<ExpenseConfirmation, Long> {
    Optional<ExpenseConfirmation> findByStoreIdAndMonthAndCategory(Long storeId, LocalDate month, ExpenseCategory category);
    List<ExpenseConfirmation> findByStoreIdAndMonthBetween(Long storeId, LocalDate from, LocalDate to);

    /** 비용과 확인을 같은 store 잠금에서 변경한다. 원래/바뀐 기간 모두 해제한다. */
    @Modifying(flushAutomatically = true)
    @Query("delete from ExpenseConfirmation c where c.storeId = :storeId and c.category = :category and c.month between :from and :to")
    void invalidate(@Param("storeId") Long storeId, @Param("category") ExpenseCategory category,
                    @Param("from") LocalDate from, @Param("to") LocalDate to);

    /** 매장 비용 확인이 마지막으로 저장된 시각 (#247 매출 분석 자료 기준 시각). 확인한 적이 없으면 null */
    @Query("select max(c.confirmedAt) from ExpenseConfirmation c where c.storeId = :storeId")
    Instant findLastConfirmedAt(@Param("storeId") Long storeId);
}
