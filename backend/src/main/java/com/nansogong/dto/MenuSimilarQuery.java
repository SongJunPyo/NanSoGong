package com.nansogong.dto;

/**
 * MenuService.findSimilarMenus 의 찾을 이름 하나.
 *
 * @param parentMenuId null 이면 기본 메뉴 중에서, 있으면 그 메뉴의 옵션 중에서 찾는다
 * @param name         POS 메뉴 · 옵션 이름
 */
public record MenuSimilarQuery(Long parentMenuId, String name) {}
