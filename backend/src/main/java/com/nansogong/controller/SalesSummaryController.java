package com.nansogong.controller;

import com.nansogong.dto.SalesCalendarResponse;
import com.nansogong.dto.SalesDailyExpenseResponse;
import com.nansogong.dto.SalesDayResponse;
import com.nansogong.dto.SalesGroupBy;
import com.nansogong.dto.SalesSummaryResponse;
import com.nansogong.service.SalesDailyExpenseService;
import com.nansogong.service.SalesSummaryService;
import lombok.RequiredArgsConstructor;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;
import java.time.YearMonth;

/** 매출 조회 (구현-5-1 · 5-2). 토큰 필요, 내 매장만. 날짜는 한국 영업일 */
@RestController
@RequestMapping("/api/stores/{storeId}/sales")
@RequiredArgsConstructor
public class SalesSummaryController {

    private final SalesSummaryService salesSummaryService;
    private final SalesDailyExpenseService salesDailyExpenseService;

    /** ?from=2026-11-01&to=2026-11-30 (둘 다 포함, 최대 366일) &groupBy=DAY &compareFrom=&compareTo= (비교 기간, 함께 보낸다) */
    @GetMapping("/summary")
    public SalesSummaryResponse summary(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate from,
                                        @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate to,
                                        @RequestParam(defaultValue = "DAY") SalesGroupBy groupBy,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate compareFrom,
                                        @RequestParam(required = false) @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate compareTo) {
        return salesSummaryService.getOverview(memberId(jwt), storeId, from, to, groupBy, compareFrom, compareTo);
    }

    /** ?month=2026-11 */
    @GetMapping("/calendar")
    public SalesCalendarResponse calendar(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                          @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return salesSummaryService.getCalendar(memberId(jwt), storeId, month);
    }

    /** 재무 캘린더의 날짜별 운영 비용 (#211). ?month=2026-11. 비용 적용일 기준이며 출금일과 다르다 */
    @GetMapping("/calendar/expenses")
    public SalesDailyExpenseResponse dailyExpenses(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                                   @RequestParam @DateTimeFormat(pattern = "yyyy-MM") YearMonth month) {
        return salesDailyExpenseService.getMonth(memberId(jwt), storeId, month);
    }

    /** 하루 상세 (전일 · 지난주 같은 요일 대비) */
    @GetMapping("/days/{date}")
    public SalesDayResponse day(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId,
                                @PathVariable @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        return salesSummaryService.getDay(memberId(jwt), storeId, date);
    }

    private Long memberId(Jwt jwt) {
        return Long.valueOf(jwt.getSubject());   // 토큰의 subject = 회원 번호
    }
}
