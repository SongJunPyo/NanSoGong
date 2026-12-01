package com.nansogong.dto;

import com.nansogong.model.MenuGroup;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

/**
 * 메뉴 카테고리 등록 요청.
 *
 * @param name     1~20자. '전체' 는 화면의 전체 보기와 겹쳐서 쓸 수 없다
 * @param seasonal 시즌 카테고리면 메뉴마다 판매 시작 · 종료 월을 받는다 (없으면 false)
 */
public record MenuCategoryRequest(
        @NotBlank @Size(max = 20) String name,
        @NotNull MenuGroup group,
        Boolean seasonal
) {}
