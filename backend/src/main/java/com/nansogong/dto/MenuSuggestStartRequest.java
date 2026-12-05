package com.nansogong.dto;

import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSuggestDirection;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Size;

import java.util.List;

/**
 * 신메뉴 추천 시작 (#133, UF-16 A 1~4단계). 모든 칸이 선택이다. direction 이 없으면 focus 만 받는 이전 방식이다.
 * 방향별 조건(재료 개수 · 키워드 등)은 MenuSuggestService 가 확인한다.
 *
 * @param focus     하고 싶은 말 (100자 안). 비우면 매장 자료로 추천한다
 * @param direction 추천 방향 STOCK(남은 재료 먼저 쓰기) · TREND(요즘 뜨는 메뉴)
 * @param menuGroup 메뉴 종류 DRINK(음료) · FOOD(푸드). direction 이 있으면 필수
 * @param itemIds   STOCK 에서 고른 재료 번호 1~3개 (사용 중 원재료)
 * @param keyword   TREND 에서 고른 트렌드 키워드 (선택, 20자 안)
 */
public record MenuSuggestStartRequest(
        @Size(max = 100) String focus,
        MenuSuggestDirection direction,
        MenuGroup menuGroup,
        List<@NotNull Long> itemIds,
        @Size(max = 20) String keyword
) {}
