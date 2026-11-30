package com.nansogong.controller;

import com.nansogong.dto.PosMenuMappingListResponse;
import com.nansogong.dto.PosMenuMappingUpdateRequest;
import com.nansogong.dto.PosMenuMappingUpdateResponse;
import com.nansogong.dto.PosMenuSyncResponse;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.service.PosMenuMappingService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.Pageable;
import org.springframework.data.web.PageableDefault;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

/** POS 메뉴 연결 (#94, 구현-1-14). 토큰 필요, 내 매장의 POS 연동만 */
@RestController
@RequestMapping("/api/stores/{storeId}/integrations/{integrationId}/pos-menu-mappings")
@RequiredArgsConstructor
public class PosMenuMappingController {

    private final PosMenuMappingService posMenuMappingService;

    /** POS 메뉴 불러오기: 새 메뉴 · 옵션은 미연결로 추가, 이미 있는 것은 이름만 갱신 */
    @PostMapping("/sync")
    public PosMenuSyncResponse sync(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long integrationId) {
        return posMenuMappingService.sync(memberId(jwt), storeId, integrationId);
    }

    /** 연결 목록 (?status=UNMAPPED 로 미연결만). 정렬은 POS 메뉴 코드 순으로 고정 */
    @GetMapping
    public PosMenuMappingListResponse list(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long integrationId,
                                           @RequestParam(required = false) PosMappingStatus status,
                                           @PageableDefault(size = 50) Pageable pageable) {
        return posMenuMappingService.list(memberId(jwt), storeId, integrationId, status, pageable);
    }

    /** 연결 · 제외 · 연결 풀기 */
    @PutMapping("/{mappingId}")
    public PosMenuMappingUpdateResponse update(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long integrationId,
                                               @PathVariable Long mappingId, @Valid @RequestBody PosMenuMappingUpdateRequest request) {
        return posMenuMappingService.update(memberId(jwt), storeId, integrationId, mappingId, request);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
