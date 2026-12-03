package com.nansogong.repository;

import com.nansogong.model.BankAccount;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface BankAccountRepository extends JpaRepository<BankAccount, Long> {

    /** 입출금 조회에 넣기로 한 매장 계좌 (is_included). 해지한 계좌도 포함한다 */
    List<BankAccount> findByStoreIdAndIncludedTrue(Long storeId);

    Page<BankAccount> findByStoreId(Long storeId, Pageable pageable);

    Optional<BankAccount> findByIdAndStoreId(Long id, Long storeId);

    /** 비용 등록·연결과 동일한 매장 잠금으로 포함 설정 변경을 직렬화한다. */
    @Query(value = "SELECT 1 FROM pg_advisory_xact_lock(139, hashtext(CAST(:storeId AS text)))", nativeQuery = true)
    Integer lockStore(@Param("storeId") Long storeId);
}
