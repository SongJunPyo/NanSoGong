package com.nansogong.dto;

import com.nansogong.model.PosMappingStatus;

import java.util.List;

/**
 * POS 메뉴 연결 행 하나.
 *
 * @param posOptionCode 기본 메뉴 연결이면 빈 문자열, 옵션 연결이면 POS 옵션 코드
 * @param posMenuName   옵션 행이면 그 POS 메뉴의 이름, 기본 메뉴 행이면 posName 과 같다. POS 메뉴 행이 없으면 null
 * @param menuId        MAPPED 일 때 연결된 앱 메뉴 · 옵션 번호, 아니면 null
 * @param recipeReady   MAPPED 기본 메뉴만: 지금 레시피가 있으면 true. 없으면 판매가 차감되지 않는다 (NEEDS_FIX).
 *                      옵션 · 미연결 · 제외는 null (옵션은 레시피가 없어도 '재료 변화 없음'으로 차감된다)
 * @param candidates    UNMAPPED 일 때 이름이 비슷한 앱 메뉴 최대 3개. 옵션 행은 그 POS 메뉴가 연결된 앱 메뉴의 옵션 중에서만.
 *                      그 밖에는 빈 목록
 */
public record PosMenuMappingResponse(
        Long mappingId,
        String posMenuCode,
        String posOptionCode,
        String posName,
        String posMenuName,
        PosMappingStatus status,
        Long menuId,
        String menuName,
        Boolean recipeReady,
        List<MenuPosCandidate> candidates
) {}
