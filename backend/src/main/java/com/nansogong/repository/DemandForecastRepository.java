package com.nansogong.repository;

import com.nansogong.model.DemandForecast;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Collection;
import java.util.List;

public interface DemandForecastRepository extends JpaRepository<DemandForecast, Long> {

    /**
     * 매장 · 예측 버전 · 메뉴들의 from ~ to (양 끝 포함) 예측. 메뉴 · 날짜 순.
     * 예측을 실행할 때마다 새 행이 쌓여서 (메뉴, 날짜)마다 data_as_of 가 가장 늦은 행만 준다.
     */
    @Query("select f from DemandForecast f where f.storeId = :storeId and f.modelVersion = :modelVersion"
            + " and f.menuId in :menuIds and f.targetDate between :from and :to"
            + " and f.dataAsOf = (select max(g.dataAsOf) from DemandForecast g"
            + "   where g.menuId = f.menuId and g.targetDate = f.targetDate and g.modelVersion = f.modelVersion)"
            + " order by f.menuId, f.targetDate")
    List<DemandForecast> findLatest(@Param("storeId") Long storeId, @Param("modelVersion") String modelVersion,
                                    @Param("menuIds") Collection<Long> menuIds,
                                    @Param("from") LocalDate from, @Param("to") LocalDate to);

    /**
     * 매장 · 예측 버전 · 메뉴들의, 집계 시각이 asOfFrom 이상 asOfTo 미만인 실행의 모든 예측 (#356 시작일별 예측).
     * 실행(dataAsOf) · 메뉴 · 날짜 순. 엔티티가 아니라 값으로 읽는다 (수만 행을 변경 감지 대상으로 두지 않게)
     */
    @Query("select f.menuId as menuId, f.targetDate as targetDate, f.predictedQty as predictedQty, f.upperQty as upperQty,"
            + " f.modelVersion as modelVersion, f.dataAsOf as dataAsOf"
            + " from DemandForecast f where f.storeId = :storeId and f.modelVersion = :modelVersion"
            + " and f.menuId in :menuIds and f.dataAsOf >= :asOfFrom and f.dataAsOf < :asOfTo"
            + " order by f.dataAsOf, f.menuId, f.targetDate")
    List<RunRow> findRuns(@Param("storeId") Long storeId, @Param("modelVersion") String modelVersion,
                                  @Param("menuIds") Collection<Long> menuIds,
                                  @Param("asOfFrom") Instant asOfFrom, @Param("asOfTo") Instant asOfTo);

    /** 이 예측 실행(매장 · 버전 · 집계 시각)을 이미 저장했는가 */
    boolean existsByStoreIdAndModelVersionAndDataAsOf(Long storeId, String modelVersion, Instant dataAsOf);

    /**
     * 이 매장에 [from, to) 사이 집계 시각의 예측 실행이 있는가 (#356 백필: 기준일 d 의 한국 날짜 하루 안).
     * 매일 04시 작업은 dataAsOf 를 실제 실행 시각으로 저장하므로 시각이 아니라 날짜로 본다.
     * excludedVersion(데모 데이터 버전)의 행은 Python 실행이 아니라 세지 않는다. 응답 버전은 부르기 전에는 모른다
     */
    boolean existsByStoreIdAndModelVersionNotAndDataAsOfGreaterThanEqualAndDataAsOfLessThan(
            Long storeId, String excludedVersion, Instant from, Instant to);

    /** findRuns 한 줄 */
    interface RunRow {
        Long getMenuId();
        LocalDate getTargetDate();
        BigDecimal getPredictedQty();
        BigDecimal getUpperQty();
        String getModelVersion();
        Instant getDataAsOf();
    }
}
