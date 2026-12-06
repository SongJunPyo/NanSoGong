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
 * 거래처 (supplier 표). 사장님이 거래처 관리(#189)에서 등록 · 수정하고, 직접 발주가 이름만 받았을 때도 만든다.
 * integration_id(API 거래처 연동, P5) · verify_status · verified_at(신규 판매처 검증, 구현-3-9)은 쓰는 기능을 만들 때 추가한다
 * (매핑하지 않은 칸은 DB 기본값: verify_status = UNVERIFIED).
 * 지우지 않는다: 발주 · 품목(주 거래처)이 supplier_id 를 참조한다.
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

    /** 연락처 · 사이트 주소 (자유 입력). 없으면 null */
    @Column(length = 255)
    private String contact;

    /** 주문부터 도착까지 기본 일수 (0 = 당일). 모르면 null: 0일로 보지 않는다 */
    private Integer leadTimeDays;

    /** 제휴 쇼핑몰 키 (app.purchase.partner-malls 의 key, #463). 그 쇼핑몰 거래처면 값, 아니면 null. 매장 안에서 유일 (부분 UNIQUE 인덱스) */
    @Column(length = 50)
    private String mallKey;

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

    /** 사장님이 거래처 관리에서 등록하는 거래처 (REGISTERED), 제휴 쇼핑몰이 아님 */
    public static PurchaseSupplier register(Long storeId, String name, PurchaseOrderChannel orderChannel, String contact,
                                            Integer leadTimeDays) {
        return register(storeId, name, orderChannel, contact, leadTimeDays, null);
    }

    /** 사장님이 거래처 관리에서 등록하는 거래처 (REGISTERED). mallKey = 제휴 쇼핑몰 키 (아니면 null) */
    public static PurchaseSupplier register(Long storeId, String name, PurchaseOrderChannel orderChannel, String contact,
                                            Integer leadTimeDays, String mallKey) {
        PurchaseSupplier supplier = new PurchaseSupplier();
        supplier.storeId = storeId;
        supplier.source = PurchaseSupplierSource.REGISTERED;
        supplier.update(name, orderChannel, contact, leadTimeDays, mallKey);
        return supplier;
    }

    /**
     * 등록 안 된 제휴 쇼핑몰의 발주 후보를 승인할 때 자동으로 만드는 거래처 (DISCOVERED, #463 · #457 결정 5).
     * 쇼핑몰이라 주문 방식은 BROWSER, 배송 기간은 모름(null)
     */
    public static PurchaseSupplier discovered(Long storeId, String name, String mallKey) {
        PurchaseSupplier supplier = new PurchaseSupplier();
        supplier.storeId = storeId;
        supplier.source = PurchaseSupplierSource.DISCOVERED;
        supplier.update(name, PurchaseOrderChannel.BROWSER, null, null, mallKey);
        return supplier;
    }

    /** 거래처 정보 수정 (보낸 값으로 통째로 바꾼다). 출처(source)는 바꾸지 않는다 */
    public void update(String name, PurchaseOrderChannel orderChannel, String contact, Integer leadTimeDays, String mallKey) {
        this.name = name.strip();
        this.orderChannel = orderChannel;
        this.contact = contact;
        this.leadTimeDays = leadTimeDays;
        this.mallKey = mallKey;
    }
}
