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

import java.time.Instant;
import java.time.LocalDate;

/**
 * 승인된 쿠폰과 POS 반영 상태 (coupon 표). 쿠폰 제안 맥락 · 검증(#150)이 진행 쿠폰 · 예산 사용액을 읽는다.
 * 승인(구현-2-8 ①, #226)이 PENDING(POS 반영 대기)으로 만든다. POS 반영은 #227 · #393 (POS 플러그인이 받아 가면 SYNCED).
 * conditions 는 승인한 최종 조건 사본(JSON). 키 모양은 아직 확정 전이라 JSON 글자 그대로 받고, 읽는 쪽(CouponSuggestService)이 너그럽게 해석한다
 *   (객체가 아닌 값 · 예전 데모 모양이 있어도 조회 전체가 실패하지 않게).
 */
@Entity
@DynamicUpdate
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

    @Column(nullable = false)
    private Long approvalId;

    @Column(nullable = false)
    private Long integrationId;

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

    @Column(length = 100)
    private String posCouponCode;

    private Instant posSyncedAt;

    /** 한 쿠폰 업무의 키 = 승인한 제안의 업무 키 (전역 UNIQUE) */
    @Column(nullable = false, length = 64)
    private String workflowKey;

    @Column(nullable = false, length = 10)
    private String creationSource = "AI";

    @Column(nullable = false, length = 12)
    private String managementStatus = "ACTIVE";

    private Long parentCouponId;

    @Column(nullable = false)
    private int revision = 1;

    private Instant stoppedAt;

    @Column(length = 64)
    private String requestFingerprint;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 승인한 쿠폰 (POS 반영 대기). conditions = 승인한 조건 사본 + maxDiscountAmount (JSON 글자) */
    public static Coupon approved(Long storeId, Long approvalId, Long integrationId, String name, String conditionsJson,
                                  LocalDate validFrom, LocalDate validTo, Integer issueQty, Integer usageLimitQty, String workflowKey) {
        Coupon c = new Coupon();
        c.storeId = storeId;
        c.approvalId = approvalId;
        c.integrationId = integrationId;
        c.name = name;
        c.conditions = conditionsJson;
        c.validFrom = validFrom;
        c.validTo = validTo;
        c.issueQty = issueQty;
        c.usageLimitQty = usageLimitQty;
        c.posSyncStatus = CouponPosSyncStatus.PENDING;
        c.workflowKey = workflowKey;
        return c;
    }

    public boolean isActive() { return "ACTIVE".equals(managementStatus); }

    /** 새 조건은 별도 쿠폰에 보관한다. 이 행의 조건과 실제 사용 기록은 바꾸지 않는다. */
    public void stop(boolean replaced, Instant at) {
        managementStatus = replaced ? "REPLACED" : "STOPPED";
        if (stoppedAt == null) stoppedAt = at;
    }

    public void ownerVersion(String source, Coupon previous, String fingerprint) {
        creationSource = source;
        parentCouponId = previous == null ? null : previous.getId();
        revision = previous == null ? 1 : Math.addExact(previous.getRevision(), 1);
        requestFingerprint = fingerprint;
    }

    // ---- POS 반영 상태 (#227). 실행(execution) 상태와 같이 바꾼다 ----

    /** POS 반영 확인 (#393: 플러그인이 받아 감) */
    public void markSynced(String posCouponCode, Instant at) {
        posSyncStatus = CouponPosSyncStatus.SYNCED;
        this.posCouponCode = posCouponCode;
        posSyncedAt = at;
    }

    /** 등록되지 않은 것이 확실한 실패. 재시도할 수 있다 */
    public void markFailed() {
        posSyncStatus = CouponPosSyncStatus.FAILED;
    }

    /** 재시도: 다시 POS 반영 대기 */
    public void markPending() {
        posSyncStatus = CouponPosSyncStatus.PENDING;
    }
}
