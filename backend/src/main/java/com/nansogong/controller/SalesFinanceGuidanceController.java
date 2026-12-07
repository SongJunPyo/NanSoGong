package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.SalesFinanceGuidanceResponse;
import com.nansogong.dto.SalesFinanceGuidanceRequest;
import com.nansogong.exception.SalesFinanceGuidanceException;
import com.nansogong.service.SalesFinanceGuidanceService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.validation.BindingResult;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/stores/{storeId}/sales/finance-guidance")
@RequiredArgsConstructor
public class SalesFinanceGuidanceController {
    private final SalesFinanceGuidanceService guidance;

    @GetMapping
    public SalesFinanceGuidanceResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @Valid @ModelAttribute SalesFinanceGuidanceRequest request, BindingResult errors) {
        if (errors.hasErrors()) throw new SalesFinanceGuidanceException();
        return guidance.get(LoginMember.id(jwt), storeId, request);
    }
}
