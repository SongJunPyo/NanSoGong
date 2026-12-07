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
 * 발주 (purchase_order 표). 사장님이 밖에서 이미 주문한 내용을 등록하는 직접 발주(MANUAL)와,
 * AI 발주 제안을 승인해 만든 승인 발주(READY_TO_SEND, #400 · #162 P4. 보내기는 P5)가 있다.
 * 결제 상태는 주문 상태와 따로 본다. 직접 발주는 앱이 결제를 확인하지 않아 UNKNOWN 이고, 확인 없이 PAID 로 바꾸지 않는다.
 * paid_amount · paid_at 은 결제 확인 기능을 만들 때 매핑한다 (지금은 NULL:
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
    // 단가를 모르는 줄이 있는 단골 가게 주문 대기(결과 입력 전)만 null (#423)
    @Column(precision = 19, scale = 2)
    private BigDecimal subtotal;

    @Column(precision = 19, scale = 2)
    private BigDecimal shippingFee;

    /** 상품 금액 + 배송비 */
    @Column(precision = 19, scale = 2)
    private BigDecimal totalAmount;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private PurchasePaymentStatus paymentStatus;

    /** 실제 결제 완료가 확인된 금액 · 시각 (#408). 미결제면 둘 다 null (DB CHECK) */
    private BigDecimal paidAmount;

    private Instant paidAt;

    /** 외부 요청 또는 직접 주문 시각 */
    private Instant orderedAt;

    private LocalDate expectedArrival;

    /** 공급처 주문번호. 발급됐다고 결제 완료는 아니다 */
    @Column(length = 100)
    private String externalOrderRef;

    /** 승인 발주의 승인 (approval). 직접 발주 · 쇼핑몰 주문 대기(승인은 줄마다, #464)는 null */
    private Long approvalId;

    /**
     * 한 발주 업무의 식별자 (전역 UNIQUE). 직접 발주는 MANUAL:{storeId}:{Idempotency-Key}, 승인 발주는 제안의 업무 키 (승인 하나에 발주 하나),
     * 쇼핑몰 주문 대기는 purchase:queue:store:{매장}:supplier:{거래처}:{만든 시각 ms}
     */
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
     * 승인 발주 (#400): 아직 보내지 않았으므로 READY_TO_SEND, 결제 전이므로 PENDING. 주문 시각은 보낼 때(P5) 정한다.
     * 끝나지 않은 발주라 입고 예정에 들어간다 (승인 뒤 다시 추천받아도 같은 양이 또 나오지 않게)
     */
    public static PurchaseOrder approved(Long storeId, Long supplierId, PurchaseOrderChannel orderMethod, Long approvalId,
                                         BigDecimal subtotal, BigDecimal shippingFee, LocalDate expectedArrival, String workflowKey) {
        PurchaseOrder order = new PurchaseOrder();
        order.storeId = storeId;
        order.supplierId = supplierId;
        order.orderMethod = orderMethod;
        order.status = PurchaseOrderStatus.READY_TO_SEND;
        order.subtotal = subtotal;
        order.shippingFee = shippingFee;
        order.totalAmount = subtotal.add(shippingFee);
        order.paymentStatus = PurchasePaymentStatus.PENDING;
        order.approvalId = approvalId;
        order.expectedArrival = expectedArrival;
        order.workflowKey = workflowKey;
        return order;
    }

    /**
     * 쇼핑몰 주문 대기 (#464 · #457 결정 6): 그 쇼핑몰 거래처의 승인한 품목을 줄로 모으는 보내기 전 발주. READY_TO_SEND · 결제 PENDING · approval_id 없음.
     * 금액 · 도착 예정일은 줄을 더하거나 뺄 때 {@link #changeAmounts} 로 다시 정한다. 처음에는 0
     */
    public static PurchaseOrder queue(Long storeId, Long supplierId, PurchaseOrderChannel orderMethod, String workflowKey) {
        if (orderMethod != PurchaseOrderChannel.BROWSER && orderMethod != PurchaseOrderChannel.MANUAL) {
            throw new IllegalArgumentException("주문 대기는 쇼핑몰 · 단골 가게만: " + orderMethod);
        }
        PurchaseOrder order = new PurchaseOrder();
        order.storeId = storeId;
        order.supplierId = supplierId;
        order.orderMethod = orderMethod;
        order.status = PurchaseOrderStatus.READY_TO_SEND;
        order.subtotal = BigDecimal.ZERO;
        order.shippingFee = BigDecimal.ZERO;
        order.totalAmount = BigDecimal.ZERO;
        order.paymentStatus = PurchasePaymentStatus.PENDING;
        order.workflowKey = workflowKey;
        return order;
    }

    /** 주문 대기인지 (보내기 전 · 승인이 줄마다 있는 쇼핑몰(BROWSER) · 단골 가게(MANUAL, #423) 발주) */
    public boolean isQueue() {
        return (orderMethod == PurchaseOrderChannel.BROWSER || orderMethod == PurchaseOrderChannel.MANUAL)
                && status == PurchaseOrderStatus.READY_TO_SEND && approvalId == null;
    }

    /** 단골 가게 주문 대기인지 (가게에 연락해 주문한 뒤 결과를 입력한다, #423) */
    public boolean isManualQueue() {
        return isQueue() && orderMethod == PurchaseOrderChannel.MANUAL;
    }

    /**
     * 주문 대기의 금액 · 도착 예정일을 남은 줄로 다시 정한다 (총액 = 상품 금액 + 배송비).
     * 상품 금액이 null(단가를 모르는 단골 가게 줄이 있음)이면 총액도 null
     */
    public void changeAmounts(BigDecimal subtotal, BigDecimal shippingFee, LocalDate expectedArrival) {
        this.subtotal = subtotal;
        this.shippingFee = shippingFee;
        this.totalAmount = subtotal == null ? null : subtotal.add(shippingFee == null ? BigDecimal.ZERO : shippingFee);
        this.expectedArrival = expectedArrival;
    }

    /**
     * 단골 가게 주문 결과 입력 (#423): 주문 대기 → REQUESTED · 결제 UNKNOWN (밖에서 주문했고 앱이 결제를 확인하지 않음, 직접 발주와 같다).
     * 금액은 부르는 쪽이 입력한 줄로 다시 계산해 준다. 부르는 쪽이 단골 가게 주문 대기인지 확인한다
     */
    public void markManualOrdered(BigDecimal subtotal, BigDecimal shippingFee, Instant orderedAt) {
        this.status = PurchaseOrderStatus.REQUESTED;
        this.paymentStatus = PurchasePaymentStatus.UNKNOWN;
        this.subtotal = subtotal;
        this.shippingFee = shippingFee;
        this.totalAmount = subtotal.add(shippingFee == null ? BigDecimal.ZERO : shippingFee);
        this.orderedAt = orderedAt;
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

    // ---- 승인 발주 보내기 결과 (#408). 부르는 쪽이 지금 상태(READY_TO_SEND · NEEDS_CHECK)를 확인한 뒤 부른다 ----

    /** 거래처가 접수함 (전부 또는 일부): → ACCEPTED. 주문 시각 · 거래처 주문번호, 거래처가 알려 준 도착 예정일이 있으면 그 날 */
    public void markAccepted(String externalOrderRef, Instant orderedAt, LocalDate expectedArrival) {
        this.status = PurchaseOrderStatus.ACCEPTED;
        this.externalOrderRef = externalOrderRef;
        this.orderedAt = orderedAt;
        if (expectedArrival != null) {
            this.expectedArrival = expectedArrival;
        }
    }

    /** 보냈는데 결과를 모름: → NEEDS_CHECK (입고 예정에는 그대로 남는다, #162 정할 것 12) */
    public void markNeedsCheck() {
        this.status = PurchaseOrderStatus.NEEDS_CHECK;
    }

    /** 결과를 모르던 주문을 사장님이 "주문됐어요"로 확인함: → REQUESTED (직접 발주와 같은 "주문함") */
    public void markRequested(String externalOrderRef, Instant orderedAt) {
        this.status = PurchaseOrderStatus.REQUESTED;
        if (externalOrderRef != null) {
            this.externalOrderRef = externalOrderRef;
        }
        this.orderedAt = orderedAt;
    }

    /** 발주 취소 (#244). 줄은 부르는 쪽이 모두 닫는다. 허용 조건(직접 발주 · 전송 전, 도착 0)은 부르는 쪽이 확인한다 */
    public void cancel() {
        this.status = PurchaseOrderStatus.CANCELED;
    }

    // ---- 쇼핑몰 주문서 (#408). 부르는 쪽이 지금 상태를 확인한 뒤 부른다 ----

    /** [주문서 만들기]: 주문 대기 → REQUESTED (열린 주문 대기에서 빠진다. 주문서 정보 유무로 "만드는 중"/"결제 기다림"을 나눈다) */
    public void markCheckoutRequested() {
        this.status = PurchaseOrderStatus.REQUESTED;
    }

    /** 주문서를 만들지 못함 · 결제 없이 만료: REQUESTED → 주문 대기(READY_TO_SEND) */
    public void markQueueReopened() {
        this.status = PurchaseOrderStatus.READY_TO_SEND;
    }

    /** 쇼핑몰 주문 내역으로 결제 확인 (#408): 결제 PAID + 금액 · 시각 · 주문번호 · 주문 시각 */
    public void markPaid(BigDecimal paidAmount, Instant paidAt, String orderNo, Instant orderedAt) {
        this.paymentStatus = PurchasePaymentStatus.PAID;
        this.paidAmount = paidAmount;
        this.paidAt = paidAt;
        if (orderNo != null) {
            this.externalOrderRef = orderNo;
        }
        if (orderedAt != null) {
            this.orderedAt = orderedAt;
        }
    }
}
