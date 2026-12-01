package com.nansogong.dto;

import com.nansogong.model.ExpenseAllocation;
import com.nansogong.model.ExpenseCategory;
import io.swagger.v3.oas.annotations.media.Schema;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;

/**
 * 재무 캘린더의 날짜별 운영 비용 한 달 (구현-5-2, #211, GET /api/stores/{storeId}/sales/calendar/expenses?month=).
 * 반영(APPLIED) 비용을 원가율 · 예상 이익과 같은 배분식으로 날짜마다 나눈다 (EVEN 균등 배분 · ON_DATE 발생일 전액).
 * 비용이 적용되는 날(적용 기간)이며 실제 출금일과 다르다.
 *
 * @param total       월 운영 비용. 반올림 전 몫을 모두 더한 뒤 한 번만 원 단위로 반올림한다 (/sales/costs 의 운영 비용과 같다)
 * @param days        1일부터 말일까지. 비용이 없는 날은 0 이고 items 가 빈 목록이다
 * @param unconfirmed 이 달의 미확인 분류 (사장님이 아직 확인하지 않음). 비어 있지 않으면 0 원이 실제 0 원인지 알 수 없다
 */
public record SalesDailyExpenseResponse(
        YearMonth month,
        BigDecimal total,
        List<Day> days,
        List<ExpenseConfirmationResponse> unconfirmed
) {
    /** @param amount 그날 몫의 합을 원 단위로 반올림한 값. 날짜를 더하면 total 과 몇 원 다를 수 있다 */
    @Schema(name = "SalesDailyExpenseDay")
    public record Day(LocalDate date, BigDecimal amount, List<Item> items) {}

    /**
     * 그날 몫이 있는 비용 한 건. 분류 · 적용 시작일 · 번호 순.
     *
     * @param amount        비용 원래 금액
     * @param appliedAmount 그날 몫 (건마다 원 단위 반올림)
     */
    @Schema(name = "SalesDailyExpenseItem")
    public record Item(Long expenseId, ExpenseCategory category, ExpenseAllocation allocation, BigDecimal amount,
                       LocalDate periodStart, LocalDate periodEnd, String memo, BigDecimal appliedAmount) {}
}
