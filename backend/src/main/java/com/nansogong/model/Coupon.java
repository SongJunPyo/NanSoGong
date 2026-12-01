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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDate;

/**
 * 승인된 쿠폰과 POS 반영 상태 (coupon 표). 쿠폰 제안 맥락 · 검증(#150)이 진행 쿠폰 · 예산 사용액을 읽는다.
 * 만들기(승인 → POS 등록)는 구현-2-8 에서 더한다. 지금은 읽기만 한다.
 * conditions 는 승인한 최종 조건 사본(JSON). 키 모양은 아직 확정 전이라 JSON 글자 그대로 받고, 읽는 쪽(CouponSuggestService)이 너그럽게 해석한다
 *   (객체가 아닌 값 · 예전 데모 모양이 있어도 조회 전체가 실패하지 않게).
 */
@Entity
@Table(name = "coupon")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Coupon {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "coupon_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false, length = 100)
    private String name;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private String conditions;

    @Column(nullable = false)
    private LocalDate validFrom;

    @Column(nullable = false)
    private LocalDate validTo;

    private Integer issueQty;

    private Integer usageLimitQty;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private CouponPosSyncStatus posSyncStatus;
}
