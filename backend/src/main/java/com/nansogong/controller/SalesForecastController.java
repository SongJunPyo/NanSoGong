package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.SalesForecastResponse;
import com.nansogong.service.SalesForecastService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/stores/{storeId}/sales")
@RequiredArgsConstructor
public class SalesForecastController {
    private final SalesForecastService forecast;

    @GetMapping("/forecast")
    public SalesForecastResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                    @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to) {
        return forecast.get(LoginMember.id(jwt), storeId, from, to);
    }
}
