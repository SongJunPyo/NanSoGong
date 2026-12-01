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

import java.time.Instant;

/**
 * 거래처 (supplier 표). 지금은 직접 발주에 필요한 만큼만 매핑했다 (이름 · 출처 · 주문 방식).
 * lead_time_days 는 재고 운영 기준(#118)이 읽기만 해서 읽기 전용으로 매핑했다 (값을 넣는 화면 · API 는 거래처 관리 기능에서).
 * integration_id · contact · verify_status · verified_at 은 거래처 관리 기능을 만들 때 추가한다
 * (매핑하지 않은 칸은 DB 기본값: verify_status = UNVERIFIED).
 */
@Entity
@Table(name = "supplier")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class PurchaseSupplier {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "supplier_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false, length = 100)
    private String name;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PurchaseSupplierSource source;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private PurchaseOrderChannel orderChannel;

    /** 주문부터 도착까지 기본 일수. 모르면 null. 읽기 전용: 이 엔티티로 저장할 때 이 칸은 건드리지 않는다 */
    @Column(insertable = false, updatable = false)
    private Integer leadTimeDays;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 직접 발주 때 이름만으로 만드는 거래처: 사장님이 등록(REGISTERED) · 직접 주문(MANUAL) */
    public static PurchaseSupplier manual(Long storeId, String name) {
        PurchaseSupplier supplier = new PurchaseSupplier();
        supplier.storeId = storeId;
        supplier.name = name.strip();
        supplier.source = PurchaseSupplierSource.REGISTERED;
        supplier.orderChannel = PurchaseOrderChannel.MANUAL;
        return supplier;
    }
}
