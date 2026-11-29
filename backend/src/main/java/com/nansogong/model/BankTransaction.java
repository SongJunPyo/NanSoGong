package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 입출금 거래 (bank_transaction 표). 날짜 기준은 금융 거래일(txn_at)이다.
 * 지금은 입출금 조회(#69)에 필요한 칸만 매핑했다. 수집(마이데이터) · 분류 수정 · 발주 연결 칸은 쓰는 기능을 만들 때 추가한다.
 */
@Entity
@Table(name = "bank_transaction")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class BankTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "bank_transaction_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long bankAccountId;

    /** 금융 거래일시. 날짜만 받았으면 한국 시간 그날 00:00:00 (txnTimePrecision = DATE) */
    @Column(nullable = false)
    private Instant txnAt;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private BankTransactionTimePrecision txnTimePrecision;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private BankTransactionDirection direction;

    /** 금액 (항상 양수. 입출금은 direction 으로 구분) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    private String description;     // 적요 · 상대방

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private BankTransactionCategory category;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private BankTransactionCategorySource categorySource;
}
