package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.SalesFundsPlanRequest;
import com.nansogong.dto.SalesFundsPlanResponse;
import com.nansogong.service.SalesFundsPlanService;
import com.nansogong.exception.SalesFundsPlanException;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;
import org.springframework.validation.BindingResult;

@RestController
@RequestMapping("/api/stores/{storeId}/sales/funds-plan")
@RequiredArgsConstructor
public class SalesFundsPlanController {
    private final SalesFundsPlanService funds;

    /** 잔액 입력을 URL·접근 로그에 남기지 않는 읽기 전용 계산 요청이다. */
    @PostMapping
    public SalesFundsPlanResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
            @Valid @RequestBody SalesFundsPlanRequest request, BindingResult errors) {
        if (errors.hasErrors()) throw new SalesFundsPlanException("입력한 기간·금액·결제일을 확인해 주세요");
        return funds.get(LoginMember.id(jwt), storeId, request);
    }
}
