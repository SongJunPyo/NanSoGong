package com.nansogong.dto;

import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.PosMappingStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * 인기 · 부진 메뉴 분석 (#116, 구현-4-4 · UF-16 1단계). 비교 기간은 바로 앞 같은 길이다.
 * 판매 변화를 특정 추천의 성과로 연결하지 않는다 (요구사항 4-4).
 *
 * @param received         기준 기간을 모두 받았는지 (받지 못한 날이 있으면 false, domain.md 매출 집계 10)
 * @param previousReceived 비교 기간을 모두 받았는지
 * @param totalQuantity    메뉴 행(분류로 거른 뒤)의 판매량 합. 기준 기간에 받은 날이 하나도 없으면 null
 * @param totalRevenue     메뉴 행의 매출 합 (원 단위). 위와 같이 null 일 수 있다
 * @param menus            앱 기본 메뉴별 행 (판매량 → 매출 → 메뉴 번호 순)
 * @param popular          인기 메뉴: 대상(eligible) 중 판매량 상위 3개
 * @param poor             부진 메뉴: 대상 중 증감률이 음수인 것을 많이 줄어든 순으로 3개
 * @param unlinked         앱 메뉴에 연결되지 않은 POS 메뉴(미연결 · 제외)의 기준 기간 판매. 카테고리 · 상위 분류로 거르면 빈 목록
 */
public record MenuAnalysisResponse(
        LocalDate from,
        LocalDate to,
        LocalDate previousFrom,
        LocalDate previousTo,
        LocalDate receivedFrom,
        Instant syncedUntil,
        boolean received,
        boolean previousReceived,
        Long totalQuantity,
        BigDecimal totalRevenue,
        List<Row> menus,
        List<Row> popular,
        List<Row> poor,
        List<Unlinked> unlinked
) {
    /**
     * @param rank           판매량 순위 (같으면 같은 순위: 1, 1, 3). 판매량이 null 이면 null
     * @param quantity       판매량 Σ(수량 − 취소 수량). 기준 기간에 받은 날이 없으면 null, 판매가 없으면 0
     * @param revenue        매출 (줄 기준 순매출, 원 단위)
     * @param changeRate     판매량 증감률 % (소수 첫째 자리). 기준 · 비교 기간을 모두 받았을 때만 계산. 받지 못한 날이 있거나 비교 기간 판매가 0 이면 null
     * @param revenueShare   메뉴 행 매출 합 중 비중 % (소수 첫째 자리). 합이 0 이면 null
     * @param eligible       인기 · 부진 대상인지
     * @param excludedReason 대상이 아니면 이유: DELETED(삭제된 메뉴) · NOT_ON_SALE(판매 중지) · OFF_SEASON(기간이 시즌 판매 기간 밖에 걸침)
     *                       · NOT_RECEIVED(받지 못한 날이 있음) · RECENTLY_LAUNCHED(비교 기간이 첫 판매 후 14일 안에 걸침)
     *                       · NO_PREVIOUS_SALES(비교 기간 판매 없음)
     * @param firstSoldDate  첫 판매 영업일 (지금 연결된 POS 코드 기준, 모두 취소된 줄 제외). 판매 기록이 없으면 null
     */
    @Schema(name = "MenuAnalysisRow")
    public record Row(
            Integer rank,
            Long menuId,
            String name,
            String category,
            MenuSaleStatus saleStatus,
            Long quantity,
            BigDecimal revenue,
            Long previousQuantity,
            BigDecimal changeRate,
            BigDecimal revenueShare,
            boolean eligible,
            String excludedReason,
            LocalDate firstSoldDate
    ) {}

    /** @param status UNMAPPED(미연결) · EXCLUDED(제외, 재고 안 씀) */
    @Schema(name = "MenuAnalysisUnlinked")
    public record Unlinked(
            Long integrationId,
            String posMenuCode,
            String posName,
            PosMappingStatus status,
            long quantity,
            BigDecimal revenue
    ) {}
}
