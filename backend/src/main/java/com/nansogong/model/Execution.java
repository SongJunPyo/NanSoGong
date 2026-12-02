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
import java.util.HashMap;
import java.util.Map;

/**
 * 승인 뒤 외부 실행 한 건 (execution 표). 같은 idempotency_key 는 한 번만 만든다 (UNIQUE).
 * 쿠폰 POS 등록(COUPON_CREATE): 승인이 PENDING 으로 만들고 (#226), POS 쿠폰 동기화 작업이 실행 · 결과 반영 · 확인한다 (#227)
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

    /** 보내기 직전 승인 범위 · 현재 조건 대조 결과 (#227, db.md "실행 직전 조건 변경"): { checkedAt, valid, issues } */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> scopeCheck;

    /** 실행 중 기록 (#227): checkCount = CHECKING 결과 조회 횟수, retryable = false 면 다시 보내도 같은 결과인 실패 */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> runtimeContext;

    /** 외부 결과 번호 (쿠폰이면 POS 쿠폰 코드) */
    @Column(length = 100)
    private String externalRef;

    /** 실패 · 확인 필요 사유 (사장님에게 보여 줄 수 있는 문장, 외부 원문 응답은 넣지 않는다) */
    @Column(length = 500)
    private String errorMsg;

    private Instant executedAt;
    private Instant lastCheckedAt;
    private Instant resolvedAt;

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

    // ---- 실행 상태 (#227). 부르는 쪽이 지금 상태를 확인한 뒤 부른다 ----

    /** 외부 호출 직전: PENDING → RUNNING */
    public void start(Instant now) {
        status = ExecutionStatus.RUNNING;
        executedAt = now;
        errorMsg = null;
    }

    /** 외부 등록 확인: → SUCCEEDED */
    public void succeed(String externalRef, Instant now) {
        status = ExecutionStatus.SUCCEEDED;
        this.externalRef = externalRef;
        errorMsg = null;
        resolvedAt = now;
    }

    /** 등록되지 않은 것이 확실한 실패: → FAILED. retryable = false 면 다시 보내도 같은 결과다 (기간 만료 · 조건 변경) */
    public void fail(String message, Instant now, boolean retryable) {
        status = ExecutionStatus.FAILED;
        errorMsg = trim(message);
        resolvedAt = now;
        Map<String, Object> context = runtimeContext == null ? new HashMap<>() : new HashMap<>(runtimeContext);
        context.put("retryable", retryable);
        runtimeContext = context;
    }

    public boolean retryable() {
        return runtimeContext == null || !Boolean.FALSE.equals(runtimeContext.get("retryable"));
    }

    /** 보내기 직전 대조 결과를 남긴다 */
    public void recordScopeCheck(Map<String, Object> result) {
        scopeCheck = result;
    }

    /** 사장님 "다시 확인" (UF-20 4): 조회 횟수를 0 으로 돌려 다음 회차에 다시 조회한다. CHECKING 일 때만 부른다 */
    public void resetChecks(String message) {
        Map<String, Object> context = runtimeContext == null ? new HashMap<>() : new HashMap<>(runtimeContext);
        context.put("checkCount", 0);
        runtimeContext = context;
        lastCheckedAt = null;              // 확인 간격은 마지막 확인(없으면 보낸 시각)부터 센다 → 보낸 지 오래라 다음 회차에 바로 조회
        errorMsg = trim(message);
    }

    /** 결과를 모름 (시간 초과 · 연결 끊김 · 5xx): → CHECKING. 확인 전에는 다시 보내지 않는다 */
    public void markChecking(String message) {
        status = ExecutionStatus.CHECKING;
        errorMsg = trim(message);
    }

    /** CHECKING 결과 조회를 한 번 했다. 조회 횟수를 돌려준다 */
    public int recordCheck(Instant now, String message) {
        int count = checkCount() + 1;
        Map<String, Object> context = runtimeContext == null ? new HashMap<>() : new HashMap<>(runtimeContext);
        context.put("checkCount", count);
        runtimeContext = context;
        lastCheckedAt = now;
        errorMsg = trim(message);
        return count;
    }

    public int checkCount() {
        return runtimeContext != null && runtimeContext.get("checkCount") instanceof Number n ? n.intValue() : 0;
    }

    /** 실패한 실행을 같은 키로 다시 보낸다: FAILED → PENDING (확인 횟수 · 사유는 지운다) */
    public void retry() {
        status = ExecutionStatus.PENDING;
        errorMsg = null;
        resolvedAt = null;
        executedAt = null;
        lastCheckedAt = null;
        runtimeContext = null;
    }

    private static String trim(String message) {
        return message == null || message.length() <= 500 ? message : message.substring(0, 500);
    }
}
