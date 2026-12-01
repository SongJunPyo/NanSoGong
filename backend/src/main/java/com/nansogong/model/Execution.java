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
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.annotations.UpdateTimestamp;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;

/**
 * 승인 뒤 외부 실행 한 건 (execution 표). 같은 idempotency_key 는 한 번만 만든다 (UNIQUE).
 * 지금은 쿠폰 POS 등록(COUPON_CREATE) 요청을 PENDING 으로 만들기만 한다 (#226). 실행 · 결과 반영은 #227
 */
@Entity
@Table(name = "execution")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Execution {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "execution_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false)
    private Long approvalId;

    private Long couponId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private ExecutionOperation operation;

    @Column(nullable = false, length = 100)
    private String idempotencyKey;

    @Enumerated(EnumType.STRING)
    @Column(name = "exec_status", nullable = false, length = 20)
    private ExecutionStatus status;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, Object> requestBody;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    public static Execution couponCreate(Long storeId, Long approvalId, Long couponId, String idempotencyKey, Map<String, Object> requestBody) {
        Execution e = new Execution();
        e.storeId = storeId;
        e.approvalId = approvalId;
        e.couponId = couponId;
        e.operation = ExecutionOperation.COUPON_CREATE;
        e.idempotencyKey = idempotencyKey;
        e.status = ExecutionStatus.PENDING;
        e.requestBody = requestBody;
        return e;
    }
}
