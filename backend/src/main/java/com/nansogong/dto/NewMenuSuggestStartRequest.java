package com.nansogong.dto;

import jakarta.validation.constraints.Size;

/** 신메뉴 추천 시작 (#133). focus: 사장님이 적은 방향 (선택, 100자 안). 비우면 매장 자료로 추천한다 */
public record NewMenuSuggestStartRequest(
        @Size(max = 100) String focus
) {}
