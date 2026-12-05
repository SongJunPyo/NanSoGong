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
import org.hibernate.annotations.DynamicUpdate;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.math.BigDecimal;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;

/**
 * 주문 항목 (sales_order_item 표). 같은 메뉴 · 같은 옵션 조합은 한 줄로 합쳐 quantity 를 늘린다.
 * 재고 차감은 deductStatus 로 추적한다: 저장할 때 PENDING, 재고 쪽(deductForSale)이 DONE · NEEDS_FIX · SKIPPED 로 바꾼다.
 * 취소는 행을 고쳐 쓰지 않고 canceledQuantity 만 늘린다. 차감 수량 = quantity − canceledQuantity.
 * DynamicUpdate: 바뀐 칸만 UPDATE 한다. 차감 상태를 저장할 때 다른 트랜잭션이 늘린 취소 수량을 옛 값으로 덮어쓰지 않게 한다 (#79 리뷰 2).
 */
@Entity
@DynamicUpdate
@Table(name = "sales_order_item")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class SalesOrderItem {

    /** 장부를 만들지 않는 매출 시연 전용 줄. 자동 차감 재시도와 실제 차감 대상에서 제외한다. */
    public static final String DEMO_SALES_ONLY = "DEMO_SALES_ONLY";

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "sales_order_item_id")
    private Long id;

    /** 매장. 주문과 같은 값 */
    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long salesOrderId;

    /** 주문 안의 줄 번호 (합친 뒤 1부터) */
    @Column(nullable = false)
    private int lineNo;

    /** POS 메뉴 코드 원문 */
    @Column(nullable = false, length = 100)
    private String posMenuCode;

    /** resolve 로 찾은 앱 메뉴. 못 찾으면 null */
    private Long menuId;

    /** 판매 당시 메뉴 이름 */
    @Column(nullable = false, length = 100)
    private String menuName;

    @Column(nullable = false)
    private int quantity;

    /** 누적 취소 수량 (0 ~ quantity) */
    @Column(nullable = false)
    private int canceledQuantity;

    /** 메뉴 1개 가격 (옵션 제외) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal unitPrice;

    /** 메뉴 1개당 옵션 가격 합 = Σ(옵션 가격 × 옵션 qty) */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal optionPrice;

    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal discountAmount;

    /** 실제 결제된 줄 금액 = (unitPrice + optionPrice) × quantity − discountAmount */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal amount;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private List<SalesOrderItemOption> options;

    /** 항목 누적 환불액 */
    @Column(nullable = false, precision = 19, scale = 2)
    private BigDecimal refundedAmount;

    /** 이 줄의 주문 유형. POS 가 줄마다 주지 않았으면 null 이고 주문(SalesOrder.orderType)을 따른다 (#358 리뷰) */
    @Enumerated(EnumType.STRING)
    @Column(length = 10)
    private SalesOrderType orderType;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SalesDeductStatus deductStatus;

    /** NEEDS_FIX 사유 */
    @Column(length = 255)
    private String processingError;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /**
     * 새 판매 항목. 옵션 가격 합과 줄 금액은 여기서 계산한다 (부르는 쪽이 따로 넣지 않는다).
     * 줄 합치기(같은 메뉴 · 옵션 → quantity 증가)는 부르는 쪽(SalesService)이 먼저 끝낸 뒤 부른다.
     * canceledQuantity: 처음 받을 때 이미 취소된 수량 (보통 0). 차감은 quantity − canceledQuantity 만큼만 한다.
     */
    public static SalesOrderItem create(Long storeId, Long salesOrderId, int lineNo, String posMenuCode, Long menuId,
                                        String menuName, int quantity, int canceledQuantity, BigDecimal unitPrice,
                                        BigDecimal discountAmount, List<SalesOrderItemOption> options) {
        return create(storeId, salesOrderId, lineNo, posMenuCode, menuId, menuName, quantity, canceledQuantity, unitPrice,
                discountAmount, options, null);
    }

    /** orderType: 이 줄의 주문 유형. null 이면 주문의 유형을 따른다 */
    public static SalesOrderItem create(Long storeId, Long salesOrderId, int lineNo, String posMenuCode, Long menuId,
                                        String menuName, int quantity, int canceledQuantity, BigDecimal unitPrice,
                                        BigDecimal discountAmount, List<SalesOrderItemOption> options, SalesOrderType orderType) {
        SalesOrderItem item = new SalesOrderItem();
        item.orderType = orderType;
        item.storeId = storeId;
        item.salesOrderId = salesOrderId;
        item.lineNo = lineNo;
        item.posMenuCode = posMenuCode;
        item.menuId = menuId;
        item.menuName = menuName;
        item.quantity = quantity;
        item.canceledQuantity = canceledQuantity;
        item.unitPrice = unitPrice;
        item.options = new ArrayList<>(options);
        item.optionPrice = options.stream()
                .map(o -> o.price().multiply(BigDecimal.valueOf(o.qty())))
                .reduce(BigDecimal.ZERO, BigDecimal::add);
        item.discountAmount = discountAmount == null ? BigDecimal.ZERO : discountAmount;
        item.amount = unitPrice.add(item.optionPrice)
                .multiply(BigDecimal.valueOf(quantity))
                .subtract(item.discountAmount);
        item.refundedAmount = BigDecimal.ZERO;
        item.deductStatus = SalesDeductStatus.PENDING;
        return item;
    }

    /**
     * 취소 재수신 반영: 누적 취소 수량을 늘린다. 줄이거나 판매 수량을 넘길 수 없다 (부르는 쪽이 먼저 걸러낸다).
     * 행의 다른 칸은 고치지 않는다. 늘어난 만큼의 재고 환원은 재고 쪽이 장부에 추가한다 (CANCEL:{id}:{누적취소수량}).
     */
    public void increaseCanceledQuantity(int newCanceledQuantity) {
        if (newCanceledQuantity <= canceledQuantity || newCanceledQuantity > quantity) {
            throw new IllegalArgumentException("취소 수량은 늘어나기만 하고 판매 수량을 넘을 수 없습니다: "
                    + canceledQuantity + " → " + newCanceledQuantity + " (판매 " + quantity + ")");
        }
        this.canceledQuantity = newCanceledQuantity;
    }

    /**
     * 재고 차감 결과 반영 (재고 쪽 deductForSale 이 SalesService 를 통해 부른다). domain.md 판매 → 재고 차감 10.
     * - PENDING 으로 되돌릴 수 없다
     * - DONE 은 끝난 상태다: DONE → DONE 은 아무것도 하지 않고, 다른 상태로는 바꿀 수 없다 (장부와 어긋난다)
     * - NEEDS_FIX 는 사유가 필요하다 (255자를 넘으면 자른다). 다른 상태로 바뀌면 사유를 지운다
     */
    public void markDeductStatus(SalesDeductStatus newStatus, String error) {
        if (newStatus == SalesDeductStatus.PENDING) {
            throw new IllegalArgumentException("차감 상태를 PENDING 으로 되돌릴 수 없습니다: " + id);
        }
        if (deductStatus == SalesDeductStatus.DONE) {
            if (newStatus == SalesDeductStatus.DONE) {
                return;
            }
            throw new IllegalStateException("차감 완료된 항목의 상태는 바꿀 수 없습니다: " + id);
        }
        if (newStatus == SalesDeductStatus.NEEDS_FIX && (error == null || error.isBlank())) {
            throw new IllegalArgumentException("NEEDS_FIX 에는 사유가 필요합니다: " + id);
        }
        this.deductStatus = newStatus;
        this.processingError = newStatus == SalesDeductStatus.NEEDS_FIX
                ? (error.length() > 255 ? error.substring(0, 255) : error)
                : null;
    }
}
