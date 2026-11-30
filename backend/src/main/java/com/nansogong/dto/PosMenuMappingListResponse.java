package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;
import org.springframework.data.domain.Page;

/**
 * POS 메뉴 연결 목록.
 *
 * @param counts   이 연동의 상태별 개수 (status 로 거른 것과 상관없이 전체). 화면의 '미연결 N'
 * @param mappings POS 메뉴 코드 → 기본 메뉴 → 옵션 코드 순
 */
public record PosMenuMappingListResponse(Counts counts, Page<PosMenuMappingResponse> mappings) {

    @Schema(name = "PosMenuMappingCounts")
    public record Counts(long mapped, long unmapped, long excluded) {}
}
