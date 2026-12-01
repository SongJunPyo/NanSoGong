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

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 메뉴별 일 판매량 예측 (demand_forecast 표). 추가만 하고 고치지 않는다.
 * 지금은 조회(#126)에 쓰는 칸만 둔다. 저장(#93)을 만들 때 나머지 칸(lower_qty · drivers 등)을 더한다.
 */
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
    private BigDecimal upperQty;

    @Column(nullable = false, length = 30)
    private String modelVersion;

    @Column(nullable = false)
    private Instant dataAsOf;
}
