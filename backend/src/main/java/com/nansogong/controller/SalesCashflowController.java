package com.nansogong.controller;

import com.nansogong.dto.SalesCashflowResponse;
import com.nansogong.dto.SalesCashflowTransactionResponse;
import com.nansogong.service.SalesCashflowService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** 입출금 조회 (#69, UF-17 5 · 6단계). 토큰 필요, 내 매장만. 날짜는 금융 거래일(한국 시간) */
@RestController
@RequestMapping("/api/stores/{storeId}/sales/cashflow")
@RequiredArgsConstructor
public class SalesCashflowController {

    private final SalesCashflowService salesCashflowService;

    /** ?from=2026-11-01&to=2026-11-30 (둘 다 포함, 최대 366일) */
    @GetMapping
    public SalesCashflowResponse cashflow(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                          @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return salesCashflowService.getCashflow(memberId(jwt), storeId, from, to);
    }

    /** 거래 내역 (최근 거래부터). 하루만 보려면 from = to */
    @GetMapping("/transactions")
    public Page<SalesCashflowTransactionResponse> transactions(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                                               @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                                               @PageableDefault(size = 20) Pageable pageable) {
        return salesCashflowService.getTransactions(memberId(jwt), storeId, from, to, pageable);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
