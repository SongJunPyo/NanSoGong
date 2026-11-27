package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.CreationTimestamp;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.Map;

/**
 * POS 주문 (sales_order 표). SalesService.saveOrders 가 저장한다.
 * 중복 방지: (integration_id, external_order_id) UNIQUE. 같은 주문이 다시 오면 새로 저장하지 않는다.
 * 취소 · 환불은 항목 행의 canceled_quantity 를 늘려서 반영한다 (docs/rules/domain.md 판매 → 재고 차감).
 */
@Entity
@Table(name = "sales_order")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesOrder {

    /** 영업일 기준 시간대 */
    private static final ZoneId BUSINESS_ZONE = ZoneId.of("Asia/Seoul");

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sales_order_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    /** 주문을 수집한 POS 연동 */
    @Column(nullable = false)
    private Long integrationId;

    /** POS 주문번호 원문 */
    @Column(nullable = false, length = 100)
    private String externalOrderId;

    @Column(nullable = false)
    private Instant orderedAt;

    /** 매출 집계용 영업일 (한국 시간) */
    @Column(nullable = false)
    private LocalDate businessDate;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private SalesOrderType orderType;

    /** 최초 결제액 (할인 반영 후, 환불 전) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal totalAmount;

    /** 할인 금액 (쿠폰 할인 포함) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal discountAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SalesOrderStatus status;

    private Instant canceledAt;

    /** 서버가 받은 시각. 늦게 들어온 주문 구분용 */
    @Column(nullable = false)
    private Instant receivedAt;

    /** 누적 취소 · 환불액 (total_amount 이하) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal refundedAmount;

    /** POS 쪽 수정 시각. 이보다 오래된 데이터가 다시 오면 반영하지 않는다 */
    private Instant sourceUpdatedAt;

    /** POS 원본 JSON. 주문 단위로 통째로 보관 */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, Object> rawPayload;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /**
     * 처음 받은 주문. 받은 시각은 지금, 환불액은 0 으로 시작한다.
     * 가정: 영업일은 주문 시각의 한국 날짜(자정 기준)다. 영업 마감 시각 설정이 생기면 바꾼다.
     */
    public static SalesOrder receive(Long storeId, Long integrationId, String externalOrderId, Instant orderedAt,
                                     SalesOrderType orderType, BigDecimal totalAmount, BigDecimal discountAmount,
                                     SalesOrderStatus status, Instant canceledAt, Instant sourceUpdatedAt,
                                     Map<String, Object> rawPayload) {
        SalesOrder order = new SalesOrder();
        order.storeId = storeId;
        order.integrationId = integrationId;
        order.externalOrderId = externalOrderId;
        order.orderedAt = orderedAt;
        order.businessDate = LocalDate.ofInstant(orderedAt, BUSINESS_ZONE);
        order.orderType = orderType == null ? SalesOrderType.UNKNOWN : orderType;
        order.totalAmount = totalAmount;
        order.discountAmount = discountAmount == null ? BigDecimal.ZERO : discountAmount;
        order.status = status;
        order.canceledAt = canceledAt;
        order.receivedAt = Instant.now();
        order.refundedAmount = BigDecimal.ZERO;
        order.sourceUpdatedAt = sourceUpdatedAt;
        order.rawPayload = new HashMap<>(rawPayload);
        return order;
    }
}
