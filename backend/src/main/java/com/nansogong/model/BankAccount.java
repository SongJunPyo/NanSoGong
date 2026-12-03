package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.time.Instant;

/**
 * 금융 연동 계좌 (bank_account 표).
 * 저장된 계좌 조회·집계 포함 설정만 제공한다. 계좌 인증·등록·잔액 수집은 하지 않는다.
 * 해지한 계좌(status = CLOSED)도 지우지 않고 과거 거래를 보존한다.
 */
@Entity
@Table(name = "bank_account")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BankAccount {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "bank_account_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long integrationId;

    @Column(nullable = false, length = 50)
    private String institutionName;

    @Column(nullable = false, length = 30)
    private String accountMask;     // 가린 계좌번호. 예: 123-***-4567

    @Column(length = 50)
    private String alias;           // 사장님이 붙인 별칭. 예: 정산 통장

    /** 입출금 조회 · 비용 중복 후보에 넣을지 (is_included) */
    @Column(name = "is_included", nullable = false)
    private boolean included;

    @Column(nullable = false, length = 10)
    private String status;

    @Column(nullable = false)
    private Instant updatedAt;

    public void changeInclusion(boolean included) {
        if (this.included == included) return;
        this.included = included;
        this.updatedAt = Instant.now();
    }
}
