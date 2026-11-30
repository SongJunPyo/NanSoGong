package com.nansogong.dto;

/**
 * POS 메뉴 불러오기 결과.
 *
 * @param added   새로 생긴 연결 행 (미연결)
 * @param renamed POS 에서 이름이 바뀌어 이름만 고친 행
 * @param total   POS 가 준 메뉴 + 옵션 수
 */
public record PosMenuSyncResponse(int added, int renamed, int total) {}
