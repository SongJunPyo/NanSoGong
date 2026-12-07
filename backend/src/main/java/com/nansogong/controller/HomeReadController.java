package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.HomeBriefingResponse;
import com.nansogong.dto.HomeCalendarResponse;
import com.nansogong.dto.HomeOverviewResponse;
import com.nansogong.service.HomeReadService;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stores/{storeId}/home")
@RequiredArgsConstructor
public class HomeReadController {
    private final HomeReadService homes;

    @GetMapping
    public HomeOverviewResponse overview(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId) {
        return homes.overview(LoginMember.id(jwt), storeId);
    }

    @GetMapping("/briefing")
    public HomeBriefingResponse briefing(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @RequestParam(defaultValue = "0") int inventoryPage,
                                        @RequestParam(defaultValue = "20") int inventorySize,
                                        @RequestParam(defaultValue = "0") int receivingPage,
                                        @RequestParam(defaultValue = "20") int receivingSize) {
        return homes.briefing(LoginMember.id(jwt), storeId, inventoryPage, inventorySize, receivingPage, receivingSize);
    }

    @GetMapping("/calendar")
    public HomeCalendarResponse calendar(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @RequestParam int year, @RequestParam int month,
                                        @RequestParam(defaultValue = "3000") int radiusMeters,
                                        @RequestParam(defaultValue = "0") int page, @RequestParam(defaultValue = "20") int size) {
        return homes.calendar(LoginMember.id(jwt), storeId, year, month, radiusMeters, page, size);
    }
}
