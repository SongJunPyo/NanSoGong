package com.nansogong.model;

/** 신메뉴 추천 방향 (UF-16 A 1단계) */
public enum MenuSuggestDirection {
    STOCK,   // 남은 재료 먼저 쓰기: 고른 재료 1~3개를 쓴다
    TREND    // 요즘 뜨는 메뉴: 검색 트렌드를 참고한다
}
