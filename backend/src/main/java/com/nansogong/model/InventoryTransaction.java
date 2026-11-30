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

import java.math.BigDecimal;
import java.time.Instant;

/**
 * 재고 변동 장부 (inventory_transaction 표). 추가만 하고 고치지 않는다: 취소도 기존 행을 고치지 않고 환원 행을 추가한다.
 * 재고 계산은 발생 시각(occurredAt) 기준이다. 반영 시각(recordedAt)은 언제 들어왔는지 기록용.
 * 중복 방지: (idempotency_key, item_id) UNIQUE. 키 모양은 docs/rules/domain.md 판매 → 재고 차감.
 */
@Entity
@Table(name = "inventory_transaction")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InventoryTransaction {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "inventory_transaction_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long itemId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private InventoryTransactionType txnType;

    /** 관리 단위 증감량. 입고 · 환원은 양수, 차감 · 폐기 · 손실은 음수 */
    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal qtyDelta;

    /** 발생 시점 단가 사본 (관리 단위 1당) */
    @Column(precision = 19, scale = 4)
    private BigDecimal unitCost;

    private Long salesOrderItemId;

    private Long receiptItemId;

    private Long reversedInventoryTransactionId;

    @Column(nullable = false)
    private Instant occurredAt;

    @Column(nullable = false)
    private Instant recordedAt;

    @Column(nullable = false, length = 100)
    private String idempotencyKey;

    @Column(length = 255)
    private String memo;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    /**
     * 단가 · 근거 행 없이 변동 한 줄을 만드는 기본 팩토리. 반영 시각은 지금.
     * 업무 코드는 유형별 팩토리를 쓴다: 판매 차감 · 취소 환원은 sale · cancel, 입고는 receipt, 폐기 · 손실은 adjustment.
     */
    public static InventoryTransaction record(Long storeId, Long itemId, InventoryTransactionType txnType,
                                              BigDecimal qtyDelta, Instant occurredAt, String idempotencyKey, String memo) {
        InventoryTransaction txn = new InventoryTransaction();
        txn.storeId = storeId;
        txn.itemId = itemId;
        txn.txnType = txnType;
        txn.qtyDelta = qtyDelta;
        txn.occurredAt = occurredAt;
        txn.recordedAt = Instant.now();
        txn.idempotencyKey = idempotencyKey;
        txn.memo = memo;
        return txn;
    }

    /**
     * 폐기 · 손실 (DISPOSAL · LOSS). qtyDelta 는 음수. 발생 시각은 실제로 버리거나 잃어버린 시각.
     * unitCost 는 발생 시각의 관리 단위 단가 사본 (MenuCostService.unitCostsAt). 단가 기록이 없으면 null
     */
    public static InventoryTransaction adjustment(Long storeId, Long itemId, InventoryTransactionType txnType, BigDecimal qtyDelta,
                                                  BigDecimal unitCost, Instant occurredAt, String idempotencyKey, String memo) {
        if (txnType != InventoryTransactionType.DISPOSAL && txnType != InventoryTransactionType.LOSS) {
            throw new IllegalArgumentException("폐기 · 손실 유형이 아닙니다: " + txnType);
        }
        InventoryTransaction txn = record(storeId, itemId, txnType, qtyDelta, occurredAt, idempotencyKey, memo);
        txn.unitCost = unitCost;
        return txn;
    }

    /** 판매 차감 키 (domain.md 판매 → 재고 차감 9). 품목과 묶어서 UNIQUE 라 한 판매 항목이 재료마다 한 행씩 쓴다 */
    public static String saleKey(Long salesOrderItemId) {
        return "SALE:" + salesOrderItemId;
    }

    /** 취소 환원 키. 누적 취소 수량이 키에 들어가서, 같은 취소를 다시 처리해도 한 번만 반영된다 */
    public static String cancelKey(Long salesOrderItemId, int cumulativeCanceled) {
        return "CANCEL:" + salesOrderItemId + ":" + cumulativeCanceled;
    }

    /** 취소 환원 행이 반영한 누적 취소 수량 (키의 마지막 숫자). 취소 환원 행이 아니면 예외 */
    public int cumulativeCanceled() {
        if (txnType != InventoryTransactionType.CANCEL) {
            throw new IllegalStateException("취소 환원 행이 아닙니다: " + id);
        }
        return Integer.parseInt(idempotencyKey.substring(idempotencyKey.lastIndexOf(':') + 1));
    }

    /**
     * 판매 차감 (SALE). qtyDelta 는 음수. 발생 시각은 판매 시각.
     * unitCost 는 판매 시각의 관리 단위 단가 사본 (MenuCostService.unitCostsAt). 단가 기록이 없으면 null
     */
    public static InventoryTransaction sale(Long storeId, Long itemId, Long salesOrderItemId, BigDecimal qtyDelta,
                                            BigDecimal unitCost, Instant occurredAt) {
        InventoryTransaction txn = record(storeId, itemId, InventoryTransactionType.SALE, qtyDelta, occurredAt,
                saleKey(salesOrderItemId), null);
        txn.salesOrderItemId = salesOrderItemId;
        txn.unitCost = unitCost;
        return txn;
    }

    /** 입고 키. 입고 확인(receipt_item) 1줄이 품목 1개에 한 행을 쓴다 */
    public static String receiptKey(Long receiptItemId) {
        return "RECEIPT:" + receiptItemId;
    }

    /**
     * 입고 (RECEIPT). qtyDelta 는 양수 (관리 단위). 발생 시각은 실제 도착 시각.
     * unitCost 는 관리 단위 단가 (발주 단가 ÷ 포장 환산, 부르는 쪽이 계산). 단가 이력 item_cost(RECEIPT_PRICE) 기록은 아직 하지 않는다
     */
    public static InventoryTransaction receipt(Long storeId, Long itemId, Long receiptItemId, BigDecimal qtyDelta,
                                               BigDecimal unitCost, Instant occurredAt) {
        InventoryTransaction txn = record(storeId, itemId, InventoryTransactionType.RECEIPT, qtyDelta, occurredAt,
                receiptKey(receiptItemId), null);
        txn.receiptItemId = receiptItemId;
        txn.unitCost = unitCost;
        return txn;
    }

    /** 취소 환원 (CANCEL). 되돌리는 판매 차감 행을 가리키고, 단가는 그 행의 단가를 그대로 쓴다. qtyDelta 는 양수 */
    public static InventoryTransaction cancel(InventoryTransaction sale, BigDecimal qtyDelta, Instant occurredAt, int cumulativeCanceled) {
        InventoryTransaction txn = record(sale.storeId, sale.itemId, InventoryTransactionType.CANCEL, qtyDelta, occurredAt,
                cancelKey(sale.salesOrderItemId, cumulativeCanceled), null);
        txn.salesOrderItemId = sale.salesOrderItemId;
        txn.reversedInventoryTransactionId = sale.id;
        txn.unitCost = sale.unitCost;
        return txn;
    }
}
