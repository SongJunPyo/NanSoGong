package com.nansogong.service;

import com.nansogong.dto.SalesBankAccountResponse;
import com.nansogong.dto.SalesBankAccountsResponse;
import com.nansogong.exception.SalesBankAccountException;
import com.nansogong.model.BankAccount;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.repository.BankAccountRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.data.domain.Pageable;
import org.springframework.data.domain.Sort;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@RequiredArgsConstructor
public class SalesBankAccountService {
    private final StoreService stores;
    private final IntegrationService integrations;
    private final BankAccountRepository accounts;

    @Transactional(readOnly = true)
    public SalesBankAccountsResponse getAccounts(Long memberId, Long storeId, Pageable pageable) {
        stores.checkOwner(memberId, storeId);
        if (pageable.getPageSize() > 100) throw new SalesBankAccountException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "계좌는 한 번에 100개까지 조회할 수 있어요");
        PageRequest page = PageRequest.of(pageable.getPageNumber(), pageable.getPageSize(), Sort.by("id"));
        return new SalesBankAccountsResponse("STORED_RECORDS", accounts.findByStoreId(storeId, page).map(SalesBankAccountResponse::from),
                integrations.getConnections(storeId, IntegrationProvider.OPEN_BANKING));
    }

    @Transactional
    public SalesBankAccountResponse changeInclusion(Long memberId, Long storeId, Long accountId, boolean included) {
        stores.checkOwner(memberId, storeId);
        accounts.lockStore(storeId);
        BankAccount account = accounts.findByIdAndStoreId(accountId, storeId).orElseThrow(() ->
                new SalesBankAccountException(HttpStatus.NOT_FOUND, "SALES_BANK_ACCOUNT_NOT_FOUND", "이 매장의 계좌를 찾을 수 없어요"));
        account.changeInclusion(included);
        return SalesBankAccountResponse.from(account);
    }
}
