package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.repository.DemandForecastRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

/** 수요 예측 (demand_forecast) 조회. 다른 도메인은 표 대신 이 서비스로 예측을 읽는다 (#126, 재고 운영 기준 #118 용). */
@Service
@RequiredArgsConstructor
public class AgentForecastService {

    private final DemandForecastRepository demandForecastRepository;
    private final AppProperties props;

    /** 예측 한 줄. upperQty 는 표에서 비어 있으면 null */
    public record DailyForecast(Long menuId, LocalDate targetDate, BigDecimal predictedQty, BigDecimal upperQty,
                                String modelVersion, Instant dataAsOf) {}

    /**
     * 매장 메뉴들의 from ~ to (양 끝 포함) 일 예측. 버전은 설정 app.forecast.model-version.
     * 예측이 없는 날 · 메뉴 · 다른 매장 메뉴는 빠진다 (0으로 채우지 않는다). 매장 권한은 부르는 쪽이 확인한다.
     */
    @Transactional(readOnly = true)
    public List<DailyForecast> dailyForecasts(Long storeId, Collection<Long> menuIds, LocalDate from, LocalDate to) {
        if (menuIds.isEmpty()) {
            return List.of();
        }
        // data_as_of 칸은 #100 에서 추가한다. 그 전에는 UNIQUE (menu_id, target_date, model_version) 라 (메뉴, 날짜)마다 한 줄이고 dataAsOf 는 null
        return demandForecastRepository
                .findByStoreIdAndModelVersionAndMenuIdInAndTargetDateBetweenOrderByMenuIdAscTargetDateAsc(
                        storeId, props.forecast().modelVersion(), menuIds, from, to)
                .stream()
                .map(f -> new DailyForecast(f.getMenuId(), f.getTargetDate(), f.getPredictedQty(), f.getUpperQty(),
                        f.getModelVersion(), null))
                .toList();
    }
}
