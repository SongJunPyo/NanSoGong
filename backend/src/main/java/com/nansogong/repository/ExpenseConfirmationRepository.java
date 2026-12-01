package com.nansogong.repository;

import com.nansogong.model.ExpenseCategory;
import com.nansogong.model.ExpenseConfirmation;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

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
}
