package com.nansogong.controller;

import com.nansogong.dto.SalesFinanceGuidanceResponse;
import com.nansogong.service.SalesFinanceGuidanceService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/stores/{storeId}/sales/finance-guidance")
@RequiredArgsConstructor
public class SalesFinanceGuidanceController {
    private final SalesFinanceGuidanceService guidance;

    @GetMapping
    public SalesFinanceGuidanceResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @RequestParam(defaultValue = "7") String days, @RequestParam(defaultValue = "OPERATING") String purpose,
            @RequestParam(defaultValue = "UNKNOWN") String prerequisite) {
        return guidance.get(Long.valueOf(jwt.getSubject()), storeId, days, purpose, prerequisite);
    }
}
