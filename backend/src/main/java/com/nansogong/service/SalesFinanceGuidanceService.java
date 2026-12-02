package com.nansogong.service;

import com.nansogong.dto.SalesFinanceGuidanceResponse;
import com.nansogong.dto.SalesFinanceGuidanceResponse.Candidate;
import com.nansogong.dto.SalesFinanceGuidanceResponse.Evidence;
import com.nansogong.exception.SalesFinanceGuidanceException;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
public class SalesFinanceGuidanceService {
    private final StoreService stores;
    private final SalesFinanceScenarioService scenarios;
    private final SalesFinanceProductCatalog catalog;
    private final Clock clock;

    @Autowired
    public SalesFinanceGuidanceService(StoreService stores, SalesFinanceScenarioService scenarios, SalesFinanceProductCatalog catalog) {
        this(stores, scenarios, catalog, Clock.systemUTC());
    }

    SalesFinanceGuidanceService(StoreService stores, SalesFinanceScenarioService scenarios, SalesFinanceProductCatalog catalog, Clock clock) {
        this.stores = stores; this.scenarios = scenarios; this.catalog = catalog; this.clock = clock;
    }

    @Transactional(readOnly = true)
    public SalesFinanceGuidanceResponse get(Long memberId, Long storeId, String days, String purpose, String prerequisite) {
        stores.checkOwner(memberId, storeId);
        if (!List.of("7", "30").contains(days) || !List.of("OPERATING", "INTERIOR", "REFINANCE").contains(purpose)
                || !List.of("UNKNOWN", "MET", "NOT_MET").contains(prerequisite)) throw new SalesFinanceGuidanceException();
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        int period = Integer.parseInt(days);
        var scenario = scenarios.get(today, period);
        // 잘못된 날짜·기간을 오늘의 계산인 것처럼 제공하지 않는다.
        var projection = SalesFinanceCalculator.calculate(scenario != null && today.equals(scenario.asOfDate()) && scenario.days() == period ? scenario : null);
        List<Candidate> candidates = List.of();
        String reason;
        if (!"AVAILABLE".equals(projection.status())) reason = "SCENARIO_INCOMPLETE";
        else if (projection.shortfall().signum() == 0) reason = "NO_SHORTFALL";
        else if ("NOT_MET".equals(prerequisite)) reason = "PURPOSE_REQUIREMENT_NOT_MET";
        else {
            candidates = catalog.candidates(purpose, prerequisite, new Evidence(projection.firstShortfallDate(), projection.minimumDate(),
                    projection.shortfall(), projection.operatingMinimum(), purpose));
            reason = candidates.isEmpty() ? "NO_MATCHING_PRODUCT" : "PURPOSE_MATCH";
        }
        return new SalesFinanceGuidanceResponse("DEMO", "RULES", today, period, purpose, prerequisite, projection, candidates, reason,
                List.of("실제 계좌·매출·비용과 분리한 공통 시연 시나리오예요.",
                        "운영 기준 100만원은 예시이며, 부족액을 곧 대출받을 금액으로 정하지 않아요.",
                        "상품 정보는 확인일의 공식 설명을 바탕으로 한 후보이며 최신 조건은 은행에서 확인해 주세요."));
    }
}
