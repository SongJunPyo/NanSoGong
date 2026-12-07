package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.MenuSearchTrendRequest;
import com.nansogong.dto.MenuSearchTrendResponse;
import com.nansogong.service.MenuSearchTrendService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stores/{storeId}/menus/search-trends")
@RequiredArgsConstructor
public class MenuSearchTrendController {
    private final MenuSearchTrendService menuSearchTrendService;

    @PostMapping
    @Operation(summary = "메뉴 후보 키워드의 네이버 검색 관심도 조회",
            description = "startDate·endDate·timeUnit(date/week/month)·keywordGroups는 필수입니다. "
                    + "최대 366일, 묶음 5개·묶음당 검색어 20개를 조회합니다. ratio는 0~100 상대 지수이며 검색 횟수나 지역 매장 방문 수가 아닙니다. "
                    + "주간·월간 시작일은 해당 주 월요일·해당 월 1일로 조정될 수 있습니다. mock=true는 시연 예시입니다.")
    public MenuSearchTrendResponse search(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                         @Valid @RequestBody MenuSearchTrendRequest request) {
        return menuSearchTrendService.search(LoginMember.id(jwt), storeId, request);
    }
}
