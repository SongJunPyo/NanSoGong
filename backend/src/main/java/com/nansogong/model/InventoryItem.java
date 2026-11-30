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
 * 재고 품목 (item 표). 원재료 · 포장재.
 * 지금은 품목 등록 · 수정에 필요한 칸만 매핑했다. 아래 칸은 쓰는 기능을 만들 때 추가한다.
 * - purchase_config: 거래처 · 발주 기능과 함께
 * default_supplier_id(주 거래처)는 재고 운영 기준(#118)이 배송 기간을 찾으려고 읽기 전용으로만 매핑했다 (지정하는 API 는 거래처 · 발주 기능에서).
 * unit_cost 는 item_cost 단가 이력의 최신값 사본이다: 이력과 같은 트랜잭션에서 changeUnitCost 로만 바꾼다 (InventoryItemService).
 * reorder_point 는 재고 현황의 부족 판단에 쓰려고 읽기 전용으로만 매핑했다 (값은 에이전트 산정 기능이 넣는다).
 * 삭제하지 않고 비활성으로 바꾼다: 재고 장부 · 실사 · 레시피가 item_id 를 참조한다.
 * 관리 단위(unit)는 등록 후 바꾸지 않는다: 이미 쌓인 레시피 · 재고 수량의 의미가 달라진다.
 */
@Entity
@Table(name = "item")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class InventoryItem {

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

    /** 주 거래처. 없으면 null. 읽기 전용: 이 엔티티로 저장 · 수정할 때 이 칸은 건드리지 않는다 */
    @Column(insertable = false, updatable = false)
    private Long defaultSupplierId;

    /** 발주 검토 기준 수량 (관리 단위). null 이면 미산정. 읽기 전용: 이 엔티티로 저장 · 수정할 때 이 칸은 건드리지 않는다 */
    @Column(precision = 19, scale = 3, insertable = false, updatable = false)
    private BigDecimal reorderPoint;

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

    /** 사용 중지. 이미 중지된 품목이면 아무것도 바뀌지 않는다 */
    public void deactivate() {
        this.active = false;
    }
}
