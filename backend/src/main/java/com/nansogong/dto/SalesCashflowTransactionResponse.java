package com.nansogong.dto;

import com.nansogong.model.BankAccount;
import com.nansogong.model.BankTransaction;
import com.nansogong.model.BankTransactionCategory;
import com.nansogong.model.BankTransactionCategorySource;
import com.nansogong.model.BankTransactionDirection;
import com.nansogong.model.BankTransactionTimePrecision;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;

/**
 * 입출금 거래 한 줄 (#69, UF-17 6단계).
 *
 * @param date          금융 거래일 (한국 시간). 캘린더 날짜와 같은 기준
 * @param txnAt         거래 시각. timePrecision 이 DATE 면 실제 시각이 아니라 그날 00:00 이므로 시각을 보여 주지 않는다
 * @param amount        금액 (항상 양수. 입금 · 출금은 direction)
 * @param category      NEEDS_CHECK 면 화면에서 "확인 필요"로 보여 준다
 */
public record SalesCashflowTransactionResponse(
        Long id,
        LocalDate date,
        Instant txnAt,
        BankTransactionTimePrecision timePrecision,
        BankTransactionDirection direction,
        BigDecimal amount,
        String description,
        BankTransactionCategory category,
        BankTransactionCategorySource categorySource,
        Account account
) {
    /** 거래가 들어온 계좌. 계좌 식별자 원문은 넣지 않고 가린 번호만 준다 */
    @Schema(name = "SalesCashflowAccount")   // Swagger 이름 (Account 가 다른 응답과 겹치지 않게)
    public record Account(Long id, String alias, String institutionName, String accountMask) {}

    public static SalesCashflowTransactionResponse from(BankTransaction txn, BankAccount account, ZoneId zone) {
        return new SalesCashflowTransactionResponse(txn.getId(), LocalDate.ofInstant(txn.getTxnAt(), zone), txn.getTxnAt(),
                txn.getTxnTimePrecision(), txn.getDirection(), txn.getAmount(), txn.getDescription(),
                txn.getCategory(), txn.getCategorySource(),
                new Account(account.getId(), account.getAlias(), account.getInstitutionName(), account.getAccountMask()));
    }
}
