package com.nansogong.dto;

import com.nansogong.model.MenuCategory;
import com.nansogong.model.MenuGroup;

/**
 * 메뉴 카테고리. 등록하지 않았지만 메뉴가 쓰는 이름(POS 에서 들어온 메뉴 등)도 id · group 이 null 인 행으로 준다.
 *
 * @param id       등록한 카테고리 번호. 등록하지 않은 이름이면 null
 * @param group    상위 분류. 등록하지 않은 이름이면 null (분류 거르기에서 빠진다)
 * @param seasonal 시즌 카테고리인지 (등록하지 않은 이름은 false)
 */
public record MenuCategoryResponse(Long id, String name, MenuGroup group, boolean seasonal) {

    public static MenuCategoryResponse from(MenuCategory category) {
        return new MenuCategoryResponse(category.getId(), category.getName(), category.getGroup(), category.isSeasonal());
    }

    public static MenuCategoryResponse unregistered(String name) {
        return new MenuCategoryResponse(null, name, null, false);
    }
}
