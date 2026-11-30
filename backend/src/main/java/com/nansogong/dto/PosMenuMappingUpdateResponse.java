package com.nansogong.dto;

import java.util.List;

/**
 * POS 메뉴 연결 바꾸기 결과.
 *
 * @param resetOptionMappingIds 기본 메뉴 연결이 바뀌어 미연결로 되돌린 옵션 연결 행 번호 (옛 메뉴의 옵션을 가리키게 되므로).
 *                              그 옵션이 들어간 판매는 NEEDS_FIX 가 되니 화면은 이 옵션들의 연결로 바로 이어 준다. 옵션 행이면 빈 목록
 */
public record PosMenuMappingUpdateResponse(PosMenuMappingResponse mapping, List<Long> resetOptionMappingIds) {}
