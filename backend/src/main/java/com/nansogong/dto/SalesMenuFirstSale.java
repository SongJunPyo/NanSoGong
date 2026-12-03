package com.nansogong.dto;

import java.time.LocalDate;

/**
 * (POS 연동, POS 메뉴 코드)의 첫 판매 영업일 (SalesSummaryService.firstSoldByPosMenu, #311 메뉴 분석이 부른다).
 * 서버 안에서만 쓰는 값이라 화면 응답으로 그대로 내보내지 않는다.
 *
 * @param firstSoldDate 모두 취소되지 않은 판매 줄이 처음 있는 영업일
 */
public record SalesMenuFirstSale(Long integrationId, String posMenuCode, LocalDate firstSoldDate) {}
