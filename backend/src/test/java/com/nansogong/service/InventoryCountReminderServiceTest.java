package com.nansogong.service;

import com.nansogong.dto.InventoryStockSummaryResponse;
import com.nansogong.model.InventoryStockCountType;
import com.nansogong.model.InventoryStockStatus;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import org.junit.jupiter.api.Test;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.stream.IntStream;

import static org.assertj.core.api.Assertions.assertThat;

/** 주간 재고 정비 알림 규칙 (DB 없이): 정비 주 · 셀 품목 고르기 · 문구 */
class InventoryCountReminderServiceTest {

    private static Instant kst(String localDateTime) {
        return ZonedDateTime.of(java.time.LocalDateTime.parse(localDateTime), InventoryCountReminderService.KST).toInstant();
    }

    @Test
    void 정비_주는_월요일_9시에_바뀐다() {
        assertThat(InventoryCountReminderService.weekStart(kst("2026-12-02T10:00"))).isEqualTo(LocalDate.of(2026, 11, 30));   // 수
        assertThat(InventoryCountReminderService.weekStart(kst("2026-11-30T09:00"))).isEqualTo(LocalDate.of(2026, 11, 30));   // 월 09:00
        assertThat(InventoryCountReminderService.weekStart(kst("2026-11-30T08:59"))).isEqualTo(LocalDate.of(2026, 11, 23));   // 월 08:59
        assertThat(InventoryCountReminderService.weekStart(kst("2026-12-06T23:59"))).isEqualTo(LocalDate.of(2026, 11, 30));   // 일
        // UTC 로는 일요일 밤이지만 한국은 월요일 09:00
        assertThat(InventoryCountReminderService.weekStart(Instant.parse("2026-12-07T00:00:00Z"))).isEqualTo(LocalDate.of(2026, 12, 7));
    }

    private static InventoryStockSummaryResponse stock(long id, String name, InventoryStockStatus status, Instant baseAt) {
        BigDecimal qty = switch (status) {
            case CHECK_NEEDED -> new BigDecimal("-10");
            case SHORTAGE -> new BigDecimal("5");
            default -> new BigDecimal("100");
        };
        return new InventoryStockSummaryResponse(id, name, ItemType.INGREDIENT, null, ItemUnit.EA, null, null, true, status, qty,
                BigDecimal.ZERO, new BigDecimal("10"), null, InventoryStockCountType.INITIAL, baseAt, null);
    }

    @Test
    void 음수_부족_오래된_순서로_고르고_최근에_센_품목은_뺀다() {
        Instant now = kst("2026-11-30T09:00");
        Instant old = now.minus(Duration.ofDays(20));
        Instant older = now.minus(Duration.ofDays(30));
        Instant recent = now.minus(Duration.ofDays(2));

        List<InventoryCountReminderService.Candidate> picked = InventoryCountReminderService.candidates(List.of(
                stock(1, "넉넉한 최근", InventoryStockStatus.ENOUGH, recent),
                stock(2, "오래된 우유", InventoryStockStatus.ENOUGH, old),
                stock(3, "더 오래된 컵", InventoryStockStatus.NO_THRESHOLD, older),
                stock(4, "부족한 시럽", InventoryStockStatus.SHORTAGE, recent),
                stock(5, "음수 원두", InventoryStockStatus.CHECK_NEEDED, recent),
                stock(6, "딱 7일", InventoryStockStatus.ENOUGH, now.minus(Duration.ofDays(7)))), now);

        assertThat(picked).extracting(c -> c.stock().itemId()).containsExactly(5L, 4L, 3L, 2L);
        assertThat(picked).extracting(InventoryCountReminderService.Candidate::reason)
                .containsExactly("CHECK_NEEDED", "SHORTAGE", "NOT_COUNTED", "NOT_COUNTED");
    }

    @Test
    void 알림에는_최대_5개만_담고_전체_수를_남긴다() {
        Instant now = kst("2026-11-30T09:00");
        List<InventoryStockSummaryResponse> stocks = IntStream.rangeClosed(1, 8)
                .mapToObj(i -> stock(i, "품목" + i, InventoryStockStatus.ENOUGH, now.minus(Duration.ofDays(10 + i))))
                .toList();
        List<InventoryCountReminderService.Candidate> all = InventoryCountReminderService.candidates(stocks, now);
        Map<String, Object> payload = InventoryCountReminderService.payload(LocalDate.of(2026, 11, 30), all.subList(0, 5), all.size());

        assertThat(payload).containsEntry("kind", "WEEKLY_COUNT").containsEntry("weekStart", "2026-11-30").containsEntry("candidateCount", 8);
        assertThat((List<?>) payload.get("items")).hasSize(5);
        @SuppressWarnings("unchecked")
        Map<String, Object> first = ((List<Map<String, Object>>) payload.get("items")).get(0);
        assertThat(first).containsEntry("itemId", 8L).containsEntry("reason", "NOT_COUNTED");
    }

    @Test
    void 요약_문구() {
        assertThat(InventoryCountReminderService.summary(3, 3)).isEqualTo("추정 재고와 실제 수량이 다를 수 있는 품목 3개만 확인하면 돼요");
        assertThat(InventoryCountReminderService.summary(5, 8)).isEqualTo("확인할 품목 8개 중 먼저 볼 5개를 골랐어요");
        assertThat(InventoryCountReminderService.summary(0, 0)).isEqualTo("꼭 확인할 품목은 없어요. 실제와 달라 보이는 품목만 실사해 주세요");
    }
}
