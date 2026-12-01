package com.nansogong.controller;

import com.nansogong.dto.SalesProfitResponse;
import com.nansogong.service.SalesProfitService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

/** 예상 이익 조회 (구현-5-5). 토큰 필요, 내 매장만. 날짜는 한국 영업일 */
@RestController
@RequestMapping("/api/stores/{storeId}/sales")
@RequiredArgsConstructor
public class SalesProfitController {

    private final SalesProfitService salesProfitService;

    /** ?from=2026-11-01&to=2026-11-30 (둘 다 포함, 최대 366일) */
    @GetMapping("/profit")
    public SalesProfitResponse profit(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                      @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return salesProfitService.getProfit(memberId(jwt), storeId, from, to);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
