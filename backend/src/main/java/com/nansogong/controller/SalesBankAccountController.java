package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.SalesBankAccountInclusionRequest;
import com.nansogong.dto.SalesBankAccountResponse;
import com.nansogong.dto.SalesBankAccountsResponse;
import com.nansogong.service.SalesBankAccountService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/stores/{storeId}/sales/bank-accounts")
@RequiredArgsConstructor
public class SalesBankAccountController {
    private final SalesBankAccountService accounts;

    @GetMapping
    public SalesBankAccountsResponse list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PageableDefault(size = 20) Pageable pageable) {
        return accounts.getAccounts(LoginMember.id(jwt), storeId, pageable);
    }

    @PatchMapping("/{accountId}")
    public SalesBankAccountResponse inclusion(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @PathVariable Long accountId, @Valid @RequestBody SalesBankAccountInclusionRequest request) {
        return accounts.changeInclusion(LoginMember.id(jwt), storeId, accountId, request.included());
    }
}
