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
import java.util.Map;

/**
 * 재고 품목 (item 표). 원재료 · 포장재.
 * 주 거래처(default_supplier_id) · 구매 설정(purchase_config)은 품목 구매 설정 API(#189)가 changePurchaseSetting 으로만 바꾼다.
 * 재고 운영 기준(#118)은 주 거래처로 배송 기간을 찾는다.
 * unit_cost 는 item_cost 단가 이력의 최신값 사본이다: 이력과 같은 트랜잭션에서 changeUnitCost 로만 바꾼다 (InventoryItemService).
 * 운영 기준(reorder_point · target_qty · policy_basis)은 매일 산정 작업이 applyPolicy 로, 부족 기준 설정(reorder_mode · reorder_buffer_days ·
 * manual_reorder_point · expected_daily_use · order_cycle_days)은 설정 API 가 changeReorderSetting · changeExpectedDailyUse · changeOrderCycleDays 로만 바꾼다 (구현-3-3, #118 · #327). 품목 등록 · 수정 API 로는 받지 않는다.
 * DynamicUpdate: 바뀐 칸만 UPDATE 한다. 품목 수정(잠금 없이 읽음)과 운영 기준 산정이 겹쳐도 서로의 칸을 옛 값으로 덮어쓰지 않게 한다.
 * 삭제하지 않고 비활성으로 바꾼다: 재고 장부 · 실사 · 레시피가 item_id 를 참조한다.
 * 관리 단위(unit)는 등록 후 바꾸지 않는다: 이미 쌓인 레시피 · 재고 수량의 의미가 달라진다.
 */
@Entity
@Table(name = "item")
@DynamicUpdate
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InventoryItem {

    /** 새 품목의 여유 일수 (item.reorder_buffer_days 기본값과 같다) */
    public static final int DEFAULT_REORDER_BUFFER_DAYS = 1;
    /** 새 품목의 주문 주기 (item.order_cycle_days 기본값과 같다) */
    public static final int DEFAULT_ORDER_CYCLE_DAYS = 7;

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "item_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ItemType itemType;

    @Column(length = 50)
    private String category;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private ItemUnit unit;

    @Column(length = 10)
    private String purchaseUnit;

    @Column(precision = 19, scale = 3)
    private BigDecimal packSize;

    /** 관리 단위 1당 현재 단가 (item_cost 최신값 사본). 단가를 넣은 적이 없으면 null */
    @Column(precision = 19, scale = 4)
    private BigDecimal unitCost;

    @Column(name = "is_active", nullable = false)
    private boolean active;

    /** 주 거래처 (같은 매장 거래처). 없으면 null */
    private Long defaultSupplierId;

    /** 주 거래처 구매 설정: 지정 상품 · 가격 기준 · 대체 허용 조건. 없으면 null */
    @JdbcTypeCode(SqlTypes.JSON)
    private InventoryPurchaseConfig purchaseConfig;

    /** 발주 검토 기준 수량 (관리 단위): 추정 재고가 이 이하면 부족. null 이면 미산정 */
    @Column(precision = 19, scale = 3, insertable = false)
    private BigDecimal reorderPoint;

    /** 목표 확보 수량 (관리 단위): 발주할 때 이만큼까지 채운다. null 이면 미산정 */
    @Column(precision = 19, scale = 3, insertable = false)
    private BigDecimal targetQty;

    /** 부족 기준 모드 (#327). AUTO 면 매일 산정한 자동 기준, MANUAL 이면 manualReorderPoint 가 최종 기준 */
    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private InventoryReorderMode reorderMode;

    /** 자동 산정 보호 기간의 여유 일수 (주 거래처 배송 기간 + 이 값). 0 ~ 7 */
    @Column(nullable = false)
    private Short reorderBufferDays;   // SMALLINT

    /** 사장님이 직접 정한 부족 기준 (관리 단위). MANUAL 일 때만 있다 */
    @Column(precision = 19, scale = 3)
    private BigDecimal manualReorderPoint;

    /** 사장님이 넣은 하루 예상 사용량 (관리 단위). 판매 기록이 7일 미만인 품목의 자동 기준에 쓴다 (#327 후속). null 이면 모름 */
    @Column(precision = 19, scale = 3)
    private BigDecimal expectedDailyUse;

    /** 주문 주기 (일, 1 ~ 7). 목표 확보 수량 = 배송 기간 + 이 값 일 치 */
    @Column(nullable = false)
    private Short orderCycleDays;   // SMALLINT

    /** 지금 기준의 근거 (예상 소모 · 여유 재고 · 배송 기간 · 산정 시각, 못 정했으면 reason). 키는 camelCase */
    @JdbcTypeCode(SqlTypes.JSON)
    @Column(insertable = false)
    private Map<String, Object> policyBasis;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 품목 등록. 처음에는 사용 중 상태다 */
    public static InventoryItem create(Long storeId, String name, ItemType itemType, String category, ItemUnit unit,
                              String purchaseUnit, BigDecimal packSize) {
        InventoryItem item = new InventoryItem();
        item.storeId = storeId;
        item.name = name.strip();
        item.itemType = itemType;
        item.category = category;
        item.unit = unit;
        item.purchaseUnit = purchaseUnit;
        item.packSize = packSize;
        item.active = true;
        item.reorderMode = InventoryReorderMode.AUTO;
        item.reorderBufferDays = (short) DEFAULT_REORDER_BUFFER_DAYS;
        item.orderCycleDays = (short) DEFAULT_ORDER_CYCLE_DAYS;
        return item;
    }

    /** 품목 정보 수정. 관리 단위(unit)는 바꿀 수 없어서 받지 않는다 */
    public void update(String name, ItemType itemType, String category, String purchaseUnit, BigDecimal packSize) {
        this.name = name.strip();
        this.itemType = itemType;
        this.category = category;
        this.purchaseUnit = purchaseUnit;
        this.packSize = packSize;
    }

    /** 현재 단가 사본 갱신. 단가 이력(item_cost)에 같은 값을 남긴 뒤에 부른다 */
    public void changeUnitCost(BigDecimal unitCost) {
        this.unitCost = unitCost;
    }

    /** 품목 구매 설정 변경 (주 거래처 + 구매 설정, 통째로). 거래처가 같은 매장 것인지는 부르는 쪽이 확인한다 */
    public void changePurchaseSetting(Long defaultSupplierId, InventoryPurchaseConfig purchaseConfig) {
        this.defaultSupplierId = defaultSupplierId;
        this.purchaseConfig = purchaseConfig;
    }

    /**
     * 운영 기준 갱신 (매일 산정 작업만 부른다). 정하지 못했으면 수량을 null 로, 근거에 사유를 넣는다.
     * 최종 기준(reorderPoint)은 자동 모드일 때만 autoReorderPoint 로 바꾼다. 직접 지정이면 그 수량을 그대로 두고 근거만 바꾼다 (#327)
     */
    public void applyPolicy(BigDecimal autoReorderPoint, BigDecimal targetQty, Map<String, Object> policyBasis) {
        this.reorderPoint = reorderMode == InventoryReorderMode.MANUAL ? manualReorderPoint : autoReorderPoint;
        this.targetQty = targetQty;
        this.policyBasis = policyBasis;
    }

    /**
     * 부족 기준 설정 변경 (#327). 값 검증(모드와 수량의 짝 · 범위)은 부르는 쪽이 한다.
     * 직접 지정 → 최종 기준 = 그 수량. 자동 → 직접 지정값을 지우고 최종 기준 = 근거의 최신 자동 기준 (없으면 null = 미산정)
     */
    public void changeReorderSetting(InventoryReorderMode mode, int bufferDays, BigDecimal manualReorderPoint) {
        this.reorderMode = mode;
        this.reorderBufferDays = (short) bufferDays;
        if (mode == InventoryReorderMode.MANUAL) {
            this.manualReorderPoint = manualReorderPoint;
            this.reorderPoint = manualReorderPoint;
        } else {
            this.manualReorderPoint = null;
            this.reorderPoint = policyBasis == null ? null : decimal(policyBasis.get("autoReorderPoint"));
        }
    }

    /** 하루 예상 사용량을 바꾼다 (부족 기준 설정 API). null 이면 지운다. 자동 기준은 다음 산정 때 바뀐다 */
    public void changeExpectedDailyUse(BigDecimal expectedDailyUse) {
        this.expectedDailyUse = expectedDailyUse;
    }

    /** 주문 주기 변경 (1 ~ 7, 설정 API 가 검증한다) */
    public void changeOrderCycleDays(int orderCycleDays) {
        this.orderCycleDays = (short) orderCycleDays;
    }

    /** 주문 주기 (1 ~ 7) */
    public int getOrderCycleDays() {
        return orderCycleDays;
    }

    /** 여유 일수 (0 ~ 7) */
    public int getReorderBufferDays() {
        return reorderBufferDays;
    }

    /** DB JSON 의 숫자 (BigDecimal · Integer · Double · 문자열이 섞일 수 있다). 숫자가 아니면 null */
    private static BigDecimal decimal(Object value) {
        if (value instanceof BigDecimal d) {
            return d;
        }
        if (value instanceof Number || value instanceof String) {
            try {
                return new BigDecimal(value.toString());
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return null;
    }

    /** 사용 중지. 이미 중지된 품목이면 아무것도 바뀌지 않는다 */
    public void deactivate() {
        this.active = false;
    }

    /** 다시 사용. 이미 사용 중이면 아무것도 바뀌지 않는다. 같은 이름 확인은 부르는 쪽이 한다 */
    public void reactivate() {
        this.active = true;
    }
}
