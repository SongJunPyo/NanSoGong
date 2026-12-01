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
import org.hibernate.annotations.CreationTimestamp;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;

/**
 * 입고 확인 (receipt_item 표). 발주 줄 1개에 이번에 도착한 수량을 정상 · 파손 · 오배송으로 나눠 남긴다 (UF-14 1 ~ 3).
 * 추가만 하고 고치지 않는다. 수량은 구매 단위. **정상 수량만** 재고에 더한다 (InventoryStockService.recordReceipt).
 * 중복 방지: idempotency_key UNIQUE = RECEIPT:{Idempotency-Key}:{purchaseOrderItemId}.
 */
@Entity
@Table(name = "receipt_item")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PurchaseReceiptItem {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "receipt_item_id")
    private Long id;

    /** 매장. 발주 줄과 같은 값 */
    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long purchaseOrderItemId;

    /** 이번에 도착한 수량 = 정상 + 파손 + 오배송 */
    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal arrivedQty;

    /** 실제 도착 시각. 입력하지 않으면 확정 시각 */
    private Instant arrivedAt;

    /** 이번 입고분 소비기한 (저장만 한다. 입고분별 잔량 관리는 범위 밖) */
    private LocalDate expiryDate;

    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal normalQty;

    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal damagedQty;

    @Column(nullable = false, precision = 19, scale = 3)
    private BigDecimal wrongQty;

    @Column(nullable = false)
    private Instant confirmedAt;

    @Column(nullable = false, length = 100)
    private String idempotencyKey;

    /** 파손 · 오배송 등 현장 확인 내용 */
    @Column(length = 500)
    private String issueNote;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    /** 입고 확인 키. 같은 확정 요청(Idempotency-Key)이 같은 발주 줄에 두 번 쓰지 않게 한다 */
    public static String key(String clientKey, Long purchaseOrderItemId) {
        return "RECEIPT:" + clientKey + ":" + purchaseOrderItemId;
    }

    public static PurchaseReceiptItem confirm(PurchaseOrderItem line, BigDecimal normalQty, BigDecimal damagedQty,
                                              BigDecimal wrongQty, Instant arrivedAt, LocalDate expiryDate,
                                              Instant confirmedAt, String idempotencyKey, String issueNote) {
        PurchaseReceiptItem receipt = new PurchaseReceiptItem();
        receipt.storeId = line.getStoreId();
        receipt.purchaseOrderItemId = line.getId();
        receipt.normalQty = normalQty;
        receipt.damagedQty = damagedQty;
        receipt.wrongQty = wrongQty;
        receipt.arrivedQty = normalQty.add(damagedQty).add(wrongQty);
        receipt.arrivedAt = arrivedAt == null ? confirmedAt : arrivedAt;
        receipt.expiryDate = expiryDate;
        receipt.confirmedAt = confirmedAt;
        receipt.idempotencyKey = idempotencyKey;
        receipt.issueNote = issueNote;
        return receipt;
    }
}
