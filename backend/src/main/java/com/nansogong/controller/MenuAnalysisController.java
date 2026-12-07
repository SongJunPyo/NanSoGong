package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.MenuAnalysisResponse;
import com.nansogong.model.MenuGroup;
import com.nansogong.service.MenuAnalysisService;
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

/** 인기 · 부진 메뉴 분석 (#116, 구현-4-4). 토큰 필요, 내 매장만 */
@RestController
@RequestMapping("/api/stores/{storeId}/menus/analysis")
@RequiredArgsConstructor
public class MenuAnalysisController {

    private final MenuAnalysisService menuAnalysisService;

    /** 기간(시작 · 종료 포함, 1 ~ 366일)의 메뉴별 판매량 · 매출 · 증감, 인기 · 부진 메뉴. 비교 기간은 바로 앞 같은 길이 */
    @GetMapping
    public MenuAnalysisResponse analyze(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                        @RequestParam(required = false) String category,
                                        @RequestParam(required = false) MenuGroup group) {
        return menuAnalysisService.analyze(LoginMember.id(jwt), storeId, from, to,
                category == null || category.isBlank() ? null : category.strip(), group);
    }
}
