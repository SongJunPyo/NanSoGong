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
import java.util.Map;

/**
 * 발주 줄 (purchase_order_item 표). 수량 · 단가는 **구매 단위**(팩)다. 재고(관리 단위, ml)로 바꿀 때는
 * 발주 당시 사본인 unitsPerOrder 를 곱한다 (나중에 품목의 포장 크기가 바뀌어도 이 발주의 환산은 그대로).
 * product_options 는 옵션 사본 기능을 만들 때 매핑한다. closed_at · close_reason 은 잔량 닫기 · 발주 취소(#244)가 쓴다.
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
    // 단가를 모르는 단골 가게 주문 대기 줄(결과 입력 전)만 null (#423)
    @Column(precision = 19, scale = 2)
    private BigDecimal unitPrice;

    /** 주문 당시 공급처 상품명 */
    @Column(nullable = false, length = 100)
    private String productName;

    /** 공급처 상품 코드 또는 URL */
    @Column(length = 255)
    private String productRef;

    /** 고른 상품 옵션 { optionId } (승인 발주, #400). 옵션 없는 상품 · 직접 발주는 null */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> productOptions;

    /** 주문 당시 구매 단위 (팩 · 박스) */
    @Column(nullable = false, length = 10)
    private String purchaseUnit;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PurchaseOrderLineStatus lineStatus;

    /** 잔량을 닫은 시각 (CLOSED_REMAINING). 닫지 않았으면 null */
    private Instant closedAt;

    /** 잔량을 닫은 이유. 예) 품절, 발주 취소: 잘못 등록 */
    @Column(length = 255)
    private String closeReason;

    /** 이 줄을 승인한 결정 (쇼핑몰 주문 대기 줄, #464). 승인 하나에 줄 하나. 그 밖의 줄은 null */
    private Long approvalId;

    /** 이 줄의 후보를 따로 샀을 때의 배송비 (쇼핑몰 주문 대기 줄, 금액 상한 계산용). 그 밖의 줄은 null */
    @Column(precision = 19, scale = 2)
    private BigDecimal shippingFee;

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

    /**
     * 쇼핑몰 주문 대기의 줄 (#464): 승인 발주 줄 + 이 줄을 승인한 결정 · 후보 단독 배송비.
     * 옵션이 있으면 product_options = { optionId, optionName } (주문서 명령의 optionName 재료, #408. 이름을 모르면 null)
     */
    public static PurchaseOrderItem queued(Long storeId, Long purchaseOrderId, Long itemId, BigDecimal quantity,
                                           BigDecimal unitsPerOrder, BigDecimal unitPrice, String productName, String productRef,
                                           String optionId, String optionName, String purchaseUnit, Long approvalId, BigDecimal shippingFee) {
        PurchaseOrderItem line = approved(storeId, purchaseOrderId, itemId, quantity, unitsPerOrder, unitPrice, productName,
                productRef, optionId, purchaseUnit);
        if (optionId != null) {
            Map<String, Object> options = new java.util.LinkedHashMap<>();
            options.put("optionId", optionId);
            options.put("optionName", optionName);
            line.productOptions = options;
        }
        line.approvalId = approvalId;
        line.shippingFee = shippingFee;
        return line;
    }

    /** 승인 발주의 줄 (#400). optionId 가 있으면 product_options = { optionId } */
    public static PurchaseOrderItem approved(Long storeId, Long purchaseOrderId, Long itemId, BigDecimal quantity,
                                             BigDecimal unitsPerOrder, BigDecimal unitPrice, String productName,
                                             String productRef, String optionId, String purchaseUnit) {
        PurchaseOrderItem line = ordered(storeId, purchaseOrderId, itemId, quantity, unitsPerOrder, unitPrice, productName,
                productRef, purchaseUnit);
        line.productOptions = optionId == null ? null : Map.of("optionId", optionId);
        return line;
    }

    /** 되돌리는 주문서 발주의 줄을 그사이 생긴 열린 주문 대기로 옮긴다 (#408) */
    public void moveTo(Long purchaseOrderId) {
        this.purchaseOrderId = purchaseOrderId;
    }

    /**
     * 남은 수량을 더 받지 않고 줄을 끝낸다 (CLOSED_REMAINING, #244). 이미 받은 수량 · 재고는 그대로다.
     * 끝난 줄(RECEIVED · REJECTED · CLOSED_REMAINING)이면 IllegalStateException: 부르는 쪽이 먼저 확인한다
     */
    /** 단골 가게 주문 결과 입력 (#423): 실제로 주문한 수량(구매 단위, 1 이상) · 단가. 승인 수량과 달라도 된다. 끝난 줄은 바꾸지 않는다 */
    public void recordManualResult(BigDecimal orderedQty, BigDecimal orderedUnitPrice) {
        if (lineStatus.isFinished()) {
            throw new IllegalStateException("이미 끝난 줄입니다: " + id + " (" + lineStatus + ")");
        }
        this.quantity = orderedQty;
        this.unitPrice = orderedUnitPrice;
    }

    public void closeRemaining(String reason, Instant at) {
        if (lineStatus.isFinished()) {
            throw new IllegalStateException("이미 끝난 줄입니다: " + id + " (" + lineStatus + ")");
        }
        this.lineStatus = PurchaseOrderLineStatus.CLOSED_REMAINING;
        this.closedAt = at;
        this.closeReason = reason;
    }

    /** 거래처가 이 줄을 접수함 (#408): ORDERED → ACCEPTED */
    public void accept() {
        if (lineStatus == PurchaseOrderLineStatus.ORDERED) {
            this.lineStatus = PurchaseOrderLineStatus.ACCEPTED;
        }
    }

    /** 거래처가 이 줄을 거절함 (#408, 품절 등): → REJECTED. 입고 예정에서 빠진다 */
    public void reject(String reason, Instant at) {
        if (lineStatus.isFinished()) {
            throw new IllegalStateException("이미 끝난 줄입니다: " + id + " (" + lineStatus + ")");
        }
        this.lineStatus = PurchaseOrderLineStatus.REJECTED;
        this.closedAt = at;
        this.closeReason = reason;
    }

    /** 이번 입고까지 도착 합계로 줄 상태를 정한다: 주문 수량에 닿으면 RECEIVED, 아니면 PARTIALLY_RECEIVED */
    public void applyReceipt(BigDecimal arrivedTotal) {
        this.lineStatus = arrivedTotal.compareTo(quantity) >= 0
                ? PurchaseOrderLineStatus.RECEIVED
                : PurchaseOrderLineStatus.PARTIALLY_RECEIVED;
    }
}
