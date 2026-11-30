package com.nansogong.dto;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 기간 판매를 POS 메뉴 코드별로 묶은 결과 (SalesSummaryService.sumByPosMenu, #116 메뉴 분석이 부른다).
 * 서버 안에서만 쓰는 값이라 화면 응답으로 그대로 내보내지 않는다.
 *
 * @param receivedFrom 받은 범위 시작 (첫 판매 영업일). 판매가 하나도 없으면 null
 * @param syncedUntil  POS 마지막 동기화 시각 (받은 범위 끝, domain.md 매출 집계 10). 없으면 null
 * @param receivedDays 기간 중 받은 날 수 (판매가 있는 날 · 받은 범위 안의 날)
 * @param totalDays    기간 일수
 * @param menus        판매가 있는 (POS 연동, POS 메뉴 코드)들. 매출은 반올림 전
 */
public record SalesMenuSales(
        LocalDate receivedFrom,
        Instant syncedUntil,
        int receivedDays,
        int totalDays,
        List<Line> menus
) {
    public boolean fullyReceived() {
        return receivedDays == totalDays;
    }

    public record Line(Long integrationId, String posMenuCode, String posName, long quantity, BigDecimal salesAmount) {}
}
