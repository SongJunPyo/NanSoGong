package com.nansogong.dto;

import com.nansogong.model.PosMappingStatus;
import jakarta.validation.constraints.NotNull;

/**
 * POS 메뉴 연결 바꾸기.
 * - MAPPED: menuId 필요. 기본 메뉴 행은 기본 메뉴에, 옵션 행은 그 POS 메뉴가 연결된 앱 메뉴의 옵션에만
 * - EXCLUDED: 재고를 쓰지 않는다 (기본 메뉴면 판매가 SKIPPED, 옵션이면 사용량 0). menuId 없이
 * - UNMAPPED: 연결 풀기. menuId 없이
 */
public record PosMenuMappingUpdateRequest(
        @NotNull PosMappingStatus status,
        Long menuId
) {}
