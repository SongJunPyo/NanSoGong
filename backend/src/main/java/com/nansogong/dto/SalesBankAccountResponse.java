package com.nansogong.dto;

import com.nansogong.model.BankAccount;

/** 인증 참조·실제 계좌 식별자·출처 미검증 잔액은 공개 응답에 넣지 않는다. */
public record SalesBankAccountResponse(Long accountId, String institutionName, String accountMask,
                                       String alias, boolean included, String status) {
    public static SalesBankAccountResponse from(BankAccount account) {
        return new SalesBankAccountResponse(account.getId(), account.getInstitutionName(), account.getAccountMask(),
                account.getAlias(), account.isIncluded(), account.getStatus());
    }
}
