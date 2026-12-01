package com.nansogong.model;

/**
 * 목표 원가율 그룹 (#185). 메뉴 카테고리의 상위 분류와 지금 기본 레시피로 정한다.
 * 음료(DRINK) 카테고리에서 기본 레시피에 품목 분류 '유제품' 재료가 있으면 MILK_DRINK, 없으면 DRINK. 푸드(FOOD) 카테고리는 DESSERT.
 * 카테고리를 등록하지 않은 메뉴는 그룹이 없다 (매장 기본 목표 원가율).
 */
public enum MenuCostGroup {
    DRINK,        // 우유 없는 음료
    MILK_DRINK,   // 우유 든 음료
    DESSERT       // 디저트
}
