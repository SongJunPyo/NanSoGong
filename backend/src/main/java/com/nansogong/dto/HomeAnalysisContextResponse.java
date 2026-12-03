package com.nansogong.dto;

import com.nansogong.model.HomeAnalysisMissing;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.PurchaseOrderStatus;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.List;

/**
 * 홈 AI 운영 분석 맥락 (#165, 홈 쪽 HomeAnalysisContextService.context). 홈 공개 응답 전체가 아니라 AI 에 필요한 집계 · 기준 시각 · 누락만 담는다.
 * 읽지 못한 칸은 null 이고 missing 에 코드가 있다 (0 으로 채우지 않는다). 개인정보(사장님 이름 · 연락처 · 주소)는 넣지 않는다.
 * 예시: contracts/home-analysis/context.response.json
 *
 * @param businessDate     분석 기준 한국 날짜 (작업 입력 그대로)
 * @param dataAsOf         맥락 숫자를 바꿀 수 있는 자료가 마지막으로 바뀐 시각 (offset 포함). 자료가 하나도 없으면 맥락을 읽은 시각.
 *                         결과의 dataAsOf 에 그대로 옮긴다 (오래된 결과 판단)
 * @param sales            오늘 매출과 지난주 같은 요일 하루 전체 비교. 읽지 못하면 null
 * @param inventory        재고 기록 확인 · 발주 검토 대상. 읽지 못하면 null
 * @param receiving        입고가 끝나지 않은 발주. 읽지 못하면 null
 * @param weather          날씨 예보 (프롬프트 참고용). 읽지 못하면 null
 * @param upcomingHolidays businessDate 부터 7일 안의 공휴일 (프롬프트 참고용). 읽지 못하면 null
 * @param missing          부족한 자료 코드
 */
public record HomeAnalysisContextResponse(
        LocalDate businessDate,
        String timezone,
        OffsetDateTime dataAsOf,
        Sales sales,
        Inventory inventory,
        Receiving receiving,
        Weather weather,
        List<Holiday> upcomingHolidays,
        List<HomeAnalysisMissing> missing
) {
    /** 재고 · 발주 목록에 넣는 최대 개수 (전체 수는 checkCount · openCount) */
    public static final int LIST_LIMIT = 10;

    /**
     * 오늘은 진행 중이고 비교 대상은 지난주 같은 요일 하루 전체다 (동시간대 비교가 아니다). 금액은 원 단위.
     *
     * @param salesAmount      오늘 매출. 받지 못했으면 null
     * @param salesChange      오늘 − 비교. 어느 쪽이 null 이면 amount · rate 가 null (매출 쪽 계산 그대로)
     * @param syncedUntil      POS 마지막 동기화 시각 (없으면 null)
     */
    @Schema(name = "HomeAnalysisSales")
    public record Sales(String comparisonBasis, LocalDate compareDate,
                        BigDecimal salesAmount, Long orderCount, BigDecimal compareSalesAmount, Long compareOrderCount,
                        SalesSummaryResponse.Change salesChange, SalesSummaryResponse.Change orderCountChange,
                        Instant syncedUntil) {}

    /**
     * @param checkCount 확인 대상 전체 수 (SHORTAGE · CHECK_NEEDED · NOT_INITIALIZED). items 는 우선순위 순으로 최대 10개
     */
    @Schema(name = "HomeAnalysisInventory")
    public record Inventory(long checkCount, long shortageCount, long checkNeededCount, long notInitializedCount, List<Item> items) {}

    /**
     * @param estimatedQty          추정 재고 (실사 수량이 아니다). 기준점이 없으면 null
     * @param expectedDepletionDate 소진 예상일. 모르면 null
     */
    @Schema(name = "HomeAnalysisInventoryItem")
    public record Item(Long itemId, String name, InventoryStockStatus status, ItemUnit unit, BigDecimal estimatedQty,
                       BigDecimal reorderPoint, BigDecimal incomingQty, LocalDate expectedDepletionDate) {}

    /** @param openCount 입고가 끝나지 않은 발주 전체 수. orders 는 최근 순 최대 10개 */
    @Schema(name = "HomeAnalysisReceiving")
    public record Receiving(long openCount, List<Order> orders) {}

    /** @param expectedArrival 거래처가 알려 준 도착 예정일. 실제 도착일로 단정하지 않는다 */
    @Schema(name = "HomeAnalysisOrder")
    public record Order(Long purchaseOrderId, String supplierName, PurchaseOrderStatus status, LocalDate expectedArrival) {}

    /** 예보다 (관측값이 아니다). mock 이면 목업 자료 */
    @Schema(name = "HomeAnalysisWeather")
    public record Weather(String source, boolean mock, String kind, OffsetDateTime forecastAt, BigDecimal temperatureC,
                          String sky, String precipitationType, int precipitationProbability) {}

    @Schema(name = "HomeAnalysisHoliday")
    public record Holiday(LocalDate date, String name) {}
}
