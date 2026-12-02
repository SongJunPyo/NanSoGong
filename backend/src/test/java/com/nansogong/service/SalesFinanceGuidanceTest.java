package com.nansogong.service;

import com.nansogong.service.SalesFinanceCalculator.Entry;
import com.nansogong.service.SalesFinanceCalculator.Scenario;
import java.math.BigDecimal;
import java.time.*;
import java.util.ArrayList;
import java.util.List;
import org.junit.jupiter.api.Test;
import org.springframework.http.HttpStatus;
import org.springframework.web.server.ResponseStatusException;
import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.Mockito.*;

class SalesFinanceGuidanceTest {
    final LocalDate today = LocalDate.of(2026, 12, 31);
    final SalesFinanceScenarioService scenarios = new SalesFinanceScenarioService();

    @Test void 칠일과_삼십일은_한국_오늘_다음날부터_월년_경계를_넘는다() {
        var stores = mock(StoreService.class);
        var service = new SalesFinanceGuidanceService(stores, scenarios, new SalesFinanceProductCatalog(),
                Clock.fixed(Instant.parse("2026-12-30T15:00:00Z"), ZoneOffset.UTC));
        for (String days : List.of("7", "30")) {
            var result = service.get(1L, 2L, days, "OPERATING", "UNKNOWN");
            assertEquals(today, result.asOfDate()); assertEquals("DEMO", result.source()); assertEquals("RULES", result.method());
            var points = result.projection().points();
            assertEquals(today, points.getFirst().date());
            assertEquals(today.plusDays(Integer.parseInt(days)), points.getLast().date());
            assertEquals(0, new BigDecimal("800000").compareTo(result.projection().minimumBalance()));
            assertEquals(0, new BigDecimal("200000").compareTo(result.projection().shortfall()));
            assertEquals(today.plusDays(3), result.projection().firstShortfallDate());
            assertEquals(1, result.candidates().size());
        }
        verify(stores, times(2)).checkOwner(1L, 2L);
    }

    @Test void 소수와_음수_잔액_및_시작일의_부족을_보존한다() {
        var entries = entries(today, new BigDecimal("0.10"), new BigDecimal("0.20"));
        var p = SalesFinanceCalculator.calculate(new Scenario("DEMO", today, 7, new BigDecimal("-0.01"), new BigDecimal("1.00"), entries));
        assertEquals(0, new BigDecimal("-0.71").compareTo(p.minimumBalance()));
        assertEquals(0, new BigDecimal("1.71").compareTo(p.shortfall()));
        assertEquals(today, p.firstShortfallDate());
        assertEquals(0, BigDecimal.ZERO.compareTo(p.surplus()));
    }

    @Test void 기준과_같거나_높으면_부족은_0이고_여유액은_시작일을_포함한_최저값이다() {
        for (String opening : List.of("1000000", "1200000")) {
            var p = SalesFinanceCalculator.calculate(new Scenario("DEMO", today, 7, new BigDecimal(opening),
                    new BigDecimal("1000000"), entries(today, new BigDecimal("100"), BigDecimal.ZERO)));
            assertEquals(0, p.shortfall().signum()); assertNull(p.firstShortfallDate());
            assertEquals(today, p.minimumDate());
            assertEquals(0, new BigDecimal(opening).subtract(new BigDecimal("1000000")).compareTo(p.surplus()));
        }
    }

    @Test void 날짜_누락_중복_순서_출처_금액_누락을_0원으로_채우지_않는다() {
        var good = scenarios.get(today, 7);
        var nullAmount = new ArrayList<>(good.entries()); nullAmount.set(2, new Entry(today.plusDays(3), null, BigDecimal.ZERO));
        var duplicate = new ArrayList<>(good.entries()); duplicate.set(1, duplicate.getFirst());
        var nullEntry = new ArrayList<>(good.entries()); nullEntry.set(0, null);
        List<Scenario> invalid = List.of(
                new Scenario("REAL", today, 7, good.openingBalance(), good.operatingMinimum(), good.entries()),
                new Scenario("DEMO", today, 7, null, good.operatingMinimum(), good.entries()),
                new Scenario("DEMO", today, 7, good.openingBalance(), good.operatingMinimum(), nullAmount),
                new Scenario("DEMO", today, 7, good.openingBalance(), good.operatingMinimum(), duplicate),
                new Scenario("DEMO", today, 7, good.openingBalance(), good.operatingMinimum(), nullEntry),
                new Scenario("DEMO", today, 7, good.openingBalance(), good.operatingMinimum(), good.entries().subList(0, 6)));
        for (var s : invalid) {
            var result = SalesFinanceCalculator.calculate(s);
            assertEquals("UNAVAILABLE", result.status()); assertNull(result.shortfall()); assertNull(result.minimumBalance()); assertTrue(result.points().isEmpty());
        }
        assertEquals("UNAVAILABLE", SalesFinanceCalculator.calculate(null).status());
    }

    @Test void 용도가_맞는_후보만_주고_조건_불일치는_제외하며_미확인_조건은_남긴다() {
        var service = new SalesFinanceGuidanceService(mock(StoreService.class), scenarios, new SalesFinanceProductCatalog(), Clock.fixed(today.atStartOfDay(ZoneOffset.UTC).toInstant(), ZoneOffset.UTC));
        for (String purpose : List.of("OPERATING", "INTERIOR", "REFINANCE")) {
            var result = service.get(1L, 2L, "7", purpose, "UNKNOWN");
            var c = result.candidates().getFirst();
            assertEquals(purpose, c.purpose()); assertEquals(purpose, c.evidence().purpose());
            assertEquals(result.projection().shortfall(), c.evidence().shortfall());
            assertFalse(c.unverifiedConditions().isEmpty()); assertNotNull(c.checkedOn());
            assertTrue(c.sourceUrl().startsWith("https://spot.wooribank.com/"));
            assertTrue(service.get(1L, 2L, "7", purpose, "NOT_MET").candidates().isEmpty());
        }
    }

    @Test void 권한을_먼저_확인하고_다른_매장이면_시나리오를_읽지_않는다() {
        var stores = mock(StoreService.class); var scenario = mock(SalesFinanceScenarioService.class);
        doThrow(new ResponseStatusException(HttpStatus.FORBIDDEN)).when(stores).checkOwner(1L, 2L);
        var service = new SalesFinanceGuidanceService(stores, scenario, new SalesFinanceProductCatalog());
        assertThrows(ResponseStatusException.class, () -> service.get(1L, 2L, "abc", "UNKNOWN", "UNKNOWN"));
        verifyNoInteractions(scenario);
    }

    private List<Entry> entries(LocalDate date, BigDecimal in, BigDecimal out) {
        return java.util.stream.IntStream.rangeClosed(1, 7).mapToObj(i -> new Entry(date.plusDays(i), in, out)).toList();
    }
}
