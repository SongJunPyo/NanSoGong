package com.nansogong.dto;

import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;

/**
 * POS 메뉴 이름과 비슷한 앱 메뉴 후보 (MenuService.findSimilarMenus).
 *
 * @param score 이름 유사도 0 ~ 1 (pg_trgm, 소수 셋째 자리). 1 이면 띄어쓰기를 빼고 같은 이름
 */
@Schema(name = "PosMenuMappingCandidate")
public record MenuPosCandidate(Long menuId, String name, BigDecimal score) {}
