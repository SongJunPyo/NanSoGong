package com.nansogong.repository;

import com.nansogong.model.BankAccount;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface BankAccountRepository extends JpaRepository<BankAccount, Long> {

    /** 입출금 조회에 넣기로 한 매장 계좌 (is_included). 해지한 계좌도 포함한다 */
    List<BankAccount> findByStoreIdAndIncludedTrue(Long storeId);
}
