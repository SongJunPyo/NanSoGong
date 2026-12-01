package com.nansogong.dto;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotEmpty;
import jakarta.validation.constraints.NotNull;

import java.util.List;

/**
 * 추천 메뉴 바로 추가 (#133, UF-16 4단계): 사장님이 확인 · 보완한 메뉴 정보와 레시피.
 * 레시피는 매장 품목만 받는다 (새 재료는 품목을 먼저 등록한다). 메뉴와 레시피를 한 트랜잭션으로 저장한다.
 */
public record MenuSuggestionAddRequest(
        @NotNull @Valid MenuRequest menu,
        @NotEmpty @Valid List<RecipeSaveRequest.Line> items
) {}
