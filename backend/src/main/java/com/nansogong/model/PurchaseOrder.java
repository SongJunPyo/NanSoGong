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
import java.time.LocalDate;
import java.util.Collection;

/**
 * 발주 (purchase_order 표). 지금은 사장님이 밖에서 이미 주문한 내용을 등록하는 직접 발주(MANUAL)만 만든다.
 * 결제 상태는 주문 상태와 따로 본다. 직접 발주는 앱이 결제를 확인하지 않아 UNKNOWN 이고, 확인 없이 PAID 로 바꾸지 않는다.
 * paid_amount · paid_at · approval_id 는 결제 확인 · 승인 실행 기능을 만들 때 매핑한다 (지금은 NULL:
 * 미결제면 둘 다 NULL 이어야 한다는 docs/rules/db.md 규칙을 지킨다).
 */
@Entity
@Table(name = "purchase_order")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PurchaseOrder {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "purchase_order_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long supplierId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PurchaseOrderChannel orderMethod;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PurchaseOrderStatus status;

    /** 상품 금액 합 (줄마다 수량 × 단가를 원 단위 아래 둘째 자리로 반올림해 더한 값) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal subtotal;

    @Column(precision = 19, scale = 2)
    private BigDecimal shippingFee;

    /** 상품 금액 + 배송비 */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PurchasePaymentStatus paymentStatus;

    /** 외부 요청 또는 직접 주문 시각 */
    private Instant orderedAt;

    private LocalDate expectedArrival;

    /** 공급처 주문번호. 발급됐다고 결제 완료는 아니다 */
    @Column(length = 100)
    private String externalOrderRef;

    /** 한 발주 업무의 식별자 (전역 UNIQUE). 직접 발주는 MANUAL:{storeId}:{Idempotency-Key} */
    @Column(nullable = false, length = 64)
    private String workflowKey;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 직접 발주: 이미 밖에서 주문했으므로 REQUESTED, 결제는 확인하지 않았으므로 UNKNOWN */
    public static PurchaseOrder manual(Long storeId, Long supplierId, BigDecimal subtotal, BigDecimal shippingFee,
                                       Instant orderedAt, LocalDate expectedArrival, String externalOrderRef, String workflowKey) {
        PurchaseOrder order = new PurchaseOrder();
        order.storeId = storeId;
        order.supplierId = supplierId;
        order.orderMethod = PurchaseOrderChannel.MANUAL;
        order.status = PurchaseOrderStatus.REQUESTED;
        order.subtotal = subtotal;
        order.shippingFee = shippingFee;
        order.totalAmount = shippingFee == null ? subtotal : subtotal.add(shippingFee);
        order.paymentStatus = PurchasePaymentStatus.UNKNOWN;
        order.orderedAt = orderedAt;
        order.expectedArrival = expectedArrival;
        order.externalOrderRef = externalOrderRef;
        order.workflowKey = workflowKey;
        return order;
    }

    /**
     * 줄 상태로 발주 상태를 다시 정한다 (입고 확정 · 잔량 닫기 뒤, #244).
     * <ul>
     *   <li>모든 줄이 끝났으면: 전부 다 받았으면 RECEIVED, 하나라도 닫힘 · 거절이면 CLOSED</li>
     *   <li>남은 줄이 있고, 받은 줄(RECEIVED · PARTIALLY_RECEIVED)이 있으면 PARTIALLY_RECEIVED</li>
     *   <li>그 밖에는 그대로 (예: 아무것도 안 받은 줄 하나만 닫았으면 REQUESTED 유지)</li>
     * </ul>
     */
    public void refreshStatus(Collection<PurchaseOrderLineStatus> lineStatuses) {
        if (lineStatuses.stream().allMatch(PurchaseOrderLineStatus::isFinished)) {
            boolean allReceived = lineStatuses.stream().allMatch(s -> s == PurchaseOrderLineStatus.RECEIVED);
            this.status = allReceived ? PurchaseOrderStatus.RECEIVED : PurchaseOrderStatus.CLOSED;
        } else if (lineStatuses.stream().anyMatch(s -> s == PurchaseOrderLineStatus.RECEIVED || s == PurchaseOrderLineStatus.PARTIALLY_RECEIVED)) {
            this.status = PurchaseOrderStatus.PARTIALLY_RECEIVED;
        }
    }

    /** 발주 취소 (#244). 줄은 부르는 쪽이 모두 닫는다. 허용 조건(직접 발주 · 전송 전, 도착 0)은 부르는 쪽이 확인한다 */
    public void cancel() {
        this.status = PurchaseOrderStatus.CANCELED;
    }
}
