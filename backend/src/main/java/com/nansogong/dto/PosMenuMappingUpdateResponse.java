package com.nansogong.dto;

/**
 * POS 메뉴 연결 바꾸기 결과.
 *
 * @param resetOptionCount 기본 메뉴 연결이 바뀌어 미연결로 되돌린 옵션 연결 수 (옛 메뉴의 옵션을 가리키게 되므로). 옵션 행이면 0
 */
public record PosMenuMappingUpdateResponse(PosMenuMappingResponse mapping, int resetOptionCount) {}
