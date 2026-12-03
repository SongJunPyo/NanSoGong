package com.nansogong.service;

import com.nansogong.dto.SalesFinanceGuidanceResponse;
import com.nansogong.dto.SalesFinanceGuidanceRequest;
import com.nansogong.dto.SalesFinanceGuidanceRequest.Prerequisite;
import com.nansogong.dto.SalesFinanceGuidanceResponse.Candidate;
import com.nansogong.dto.SalesFinanceGuidanceResponse.Evidence;
import com.nansogong.exception.SalesFinanceGuidanceException;
import lombok.extern.slf4j.Slf4j;
import java.time.Clock;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.dao.DataAccessResourceFailureException;
import org.springframework.dao.TransientDataAccessException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.CannotCreateTransactionException;
import org.springframework.web.server.ResponseStatusException;

@Slf4j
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

    public SalesFinanceGuidanceResponse get(Long memberId, Long storeId, SalesFinanceGuidanceRequest request) {
        checkOwner(memberId, storeId);
        LocalDate today = LocalDate.now(clock.withZone(ZoneId.of("Asia/Seoul")));
        int period = request.days();
        var purpose = request.purpose();
        var prerequisite = request.prerequisite();
        var scenario = scenarios.get(today, period);
        var projection = SalesFinanceCalculator.calculate(scenario, today, period);
        List<Candidate> candidates = List.of();
        String reason;
        if (!"AVAILABLE".equals(projection.status())) reason = "SCENARIO_INCOMPLETE";
        else if (projection.shortfall().signum() == 0) reason = "NO_SHORTFALL";
        else if (prerequisite == Prerequisite.NOT_MET) reason = "PURPOSE_REQUIREMENT_NOT_MET";
        else {
            candidates = catalog.candidates(purpose, new Evidence(projection.firstShortfallDate(), projection.minimumDate(),
                    projection.shortfall(), projection.operatingMinimum(), purpose.name()));
            reason = candidates.isEmpty() ? "NO_MATCHING_PRODUCT" : "PURPOSE_MATCH";
        }
        return new SalesFinanceGuidanceResponse("DEMO", "RULES", today, period, purpose.name(), prerequisite.name(), projection, candidates, reason,
                List.of("실제 계좌·매출·비용과 분리한 예시예요. 7일과 30일은 서로 다른 자금 상황이며 기간을 연장한 결과가 아니에요.",
                        "운영 기준 100만원은 예시이며, 부족액을 곧 대출받을 금액으로 정하지 않아요.",
                        "상품 정보는 확인일의 공식 설명을 바탕으로 한 후보이며 최신 조건은 은행에서 확인해 주세요."));
    }

    private void checkOwner(Long memberId, Long storeId) {
        try {
            // 소유권 조회만 StoreService의 읽기 트랜잭션을 사용한다. 계산·후보 선택은 DB를 쓰지 않는다.
            stores.checkOwner(memberId, storeId);
        } catch (ResponseStatusException exception) {
            if (exception.getStatusCode().value() == HttpStatus.FORBIDDEN.value()) throw SalesFinanceGuidanceException.forbidden();
            throw exception;
        } catch (TransientDataAccessException | DataAccessResourceFailureException | CannotCreateTransactionException exception) {
            log.warn("금융 안내 소유권 조회 일시 오류: {}", exception.getClass().getSimpleName());
            throw SalesFinanceGuidanceException.unavailable();
        }
    }
}
