package com.nansogong.repository;

import com.nansogong.model.DemandForecast;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface DemandForecastRepository extends JpaRepository<DemandForecast, Long> {

    /** 매장 · 예측 버전 · 메뉴들의 from ~ to (양 끝 포함) 예측. 메뉴 · 날짜 순 */
    List<DemandForecast> findByStoreIdAndModelVersionAndMenuIdInAndTargetDateBetweenOrderByMenuIdAscTargetDateAsc(
            Long storeId, String modelVersion, Collection<Long> menuIds, LocalDate from, LocalDate to);
}
