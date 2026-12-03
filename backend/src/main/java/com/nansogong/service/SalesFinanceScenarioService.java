package com.nansogong.service;

import com.nansogong.service.SalesFinanceCalculator.Entry;
import com.nansogong.service.SalesFinanceCalculator.Scenario;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import org.springframework.stereotype.Service;

/** 기존 화면의 예시 금액을 상대 날짜로 제공한다. 실제 매장 자료를 읽지 않는다. */
@Service
public class SalesFinanceScenarioService {
    public Scenario get(LocalDate today, int days) {
        long[][] firstWeek = {{700000, 200000}, {400000, 1000000}, {200000, 2500000},
                {300000, 100000}, {300000, 100000}, {300000, 100000}, {200000, 100000}};
        List<Entry> entries = new ArrayList<>();
        for (int i = 1; i <= days; i++) {
            long settlement = i <= 7 ? firstWeek[i - 1][0] : 350000;
            long expense = i <= 7 ? firstWeek[i - 1][1] : (i == 28 ? 1650000 : 250000);
            entries.add(new Entry(today.plusDays(i), BigDecimal.valueOf(settlement), BigDecimal.valueOf(expense)));
        }
        // 7일 부족·30일 여유를 각각 살펴보는 독립 예시다. 같은 예측의 기간 연장이 아니다.
        long openingBalance = days == 30 ? 4000000 : 3200000;
        return new Scenario("DEMO", today, days, BigDecimal.valueOf(openingBalance), BigDecimal.valueOf(1000000), List.copyOf(entries));
    }
}
