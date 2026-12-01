package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.Immutable;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/** 메뉴별 일 판매량 예측 (demand_forecast 표). 추가만 하고 고치지 않는다. created_at 은 DB 기본값 */
@Entity
@Immutable
@Table(name = "demand_forecast")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class DemandForecast {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "demand_forecast_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long menuId;

    @Column(nullable = false)
    private LocalDate targetDate;

    @Column(nullable = false, precision = 10, scale = 2)
    private BigDecimal predictedQty;

    @Column(precision = 10, scale = 2)
    private BigDecimal lowerQty;

    @Column(precision = 10, scale = 2)
    private BigDecimal upperQty;

    @Column(nullable = false, length = 30)
    private String modelVersion;

    /** 화면 근거 표시용 판매 기반 요인. 키는 예측기마다 다르다 */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> drivers;

    @Column(nullable = false)
    private Instant dataAsOf;

    public static DemandForecast create(Long storeId, Long menuId, LocalDate targetDate, BigDecimal predictedQty,
                                        BigDecimal lowerQty, BigDecimal upperQty, String modelVersion,
                                        Map<String, Object> drivers, Instant dataAsOf) {
        DemandForecast f = new DemandForecast();
        f.storeId = storeId;
        f.menuId = menuId;
        f.targetDate = targetDate;
        f.predictedQty = predictedQty;
        f.lowerQty = lowerQty;
        f.upperQty = upperQty;
        f.modelVersion = modelVersion;
        f.drivers = drivers;
        f.dataAsOf = dataAsOf;
        return f;
    }
}
