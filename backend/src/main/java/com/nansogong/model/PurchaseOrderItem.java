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
import org.hibernate.annotations.UpdateTimestamp;

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 발주 줄 (purchase_order_item 표). 수량 · 단가는 **구매 단위**(팩)다. 재고(관리 단위, ml)로 바꿀 때는
 * 발주 당시 사본인 unitsPerOrder 를 곱한다 (나중에 품목의 포장 크기가 바뀌어도 이 발주의 환산은 그대로).
 * product_options · closed_at · close_reason 은 옵션 사본 · 잔량 종료 기능을 만들 때 매핑한다.
 */
@Entity
@Table(name = "purchase_order_item")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PurchaseOrderItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "purchase_order_item_id")
    private Long id;

    /** 매장. 발주와 같은 값 */
    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long purchaseOrderId;

    @Column(nullable = false)
    private Long itemId;

    /** 주문 수량 (구매 단위) */
    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal quantity;

    /** 구매 단위 1개 = 관리 단위 몇 개 (발주 당시 사본) */
    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal unitsPerOrder;

    /** 구매 단위 1개 가격 */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal unitPrice;

    /** 주문 당시 공급처 상품명 */
    @Column(nullable = false, length = 100)
    private String productName;

    /** 공급처 상품 코드 또는 URL */
    @Column(length = 255)
    private String productRef;

    /** 주문 당시 구매 단위 (팩 · 박스) */
    @Column(nullable = false, length = 10)
    private String purchaseUnit;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PurchaseOrderLineStatus lineStatus;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 직접 발주 줄. 처음에는 ORDERED */
    public static PurchaseOrderItem ordered(Long storeId, Long purchaseOrderId, Long itemId, BigDecimal quantity,
                                            BigDecimal unitsPerOrder, BigDecimal unitPrice, String productName,
                                            String productRef, String purchaseUnit) {
        PurchaseOrderItem line = new PurchaseOrderItem();
        line.storeId = storeId;
        line.purchaseOrderId = purchaseOrderId;
        line.itemId = itemId;
        line.quantity = quantity;
        line.unitsPerOrder = unitsPerOrder;
        line.unitPrice = unitPrice;
        line.productName = productName.strip();
        line.productRef = productRef;
        line.purchaseUnit = purchaseUnit.strip();
        line.lineStatus = PurchaseOrderLineStatus.ORDERED;
        return line;
    }

    /** 이번 입고까지 도착 합계로 줄 상태를 정한다: 주문 수량에 닿으면 RECEIVED, 아니면 PARTIALLY_RECEIVED */
    public void applyReceipt(BigDecimal arrivedTotal) {
        this.lineStatus = arrivedTotal.compareTo(quantity) >= 0
                ? PurchaseOrderLineStatus.RECEIVED
                : PurchaseOrderLineStatus.PARTIALLY_RECEIVED;
    }
}
