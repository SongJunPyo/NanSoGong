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

    /** 발주 전송 대상 (PURCHASE_ORDER_SEND, #408) */
    private Long purchaseOrderId;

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

    /** 사장님에게 보여 줄 결과 · 확인된 성공 범위 (발주면 접수 · 거절 줄, #408). 키는 camelCase */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> resultSummary;

    /** 외부 결과 번호 (쿠폰이면 POS 쿠폰 코드, 발주면 거래처 주문번호) */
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

    /** 승인한 발주를 거래처에 보내는 실행 (#408). 승인과 같은 트랜잭션에서 만든다 */
    public static Execution purchaseOrderSend(Long storeId, Long approvalId, Long purchaseOrderId, String idempotencyKey,
                                              Map<String, Object> requestBody) {
        Execution e = new Execution();
        e.storeId = storeId;
        e.approvalId = approvalId;
        e.purchaseOrderId = purchaseOrderId;
        e.operation = ExecutionOperation.PURCHASE_ORDER_SEND;
        e.idempotencyKey = idempotencyKey;
        e.status = ExecutionStatus.PENDING;
        e.requestBody = requestBody;
        return e;
    }

    /**
     * 쇼핑몰 주문서 만들기 실행 (#408). [주문서 만들기] 한 번 = 실행 하나, 누르는 순간 RUNNING (보낼 명령을 함께 기록한다).
     * approvalId 는 주문 대기 첫 줄의 승인(대표). runtime_context = { commands: [], payment: null }
     */
    public static Execution purchaseCheckout(Long storeId, Long approvalId, Long purchaseOrderId, String idempotencyKey,
                                             Map<String, Object> requestBody, Instant now) {
        Execution e = new Execution();
        e.storeId = storeId;
        e.approvalId = approvalId;
        e.purchaseOrderId = purchaseOrderId;
        e.operation = ExecutionOperation.PURCHASE_CHECKOUT;
        e.idempotencyKey = idempotencyKey;
        e.status = ExecutionStatus.RUNNING;
        e.executedAt = now;
        e.requestBody = requestBody;
        Map<String, Object> context = new HashMap<>();
        context.put("commands", java.util.List.of());
        context.put("payment", null);
        e.runtimeContext = context;
        return e;
    }

    /** 주문서 실행의 진행 정보를 통째로 바꾼다 (#408, 명령 기록 · 결제 확인) */
    public void replaceRuntimeContext(Map<String, Object> context) {
        this.runtimeContext = context;
    }

    /** 주문서 결과 요약 · 안내를 남긴다 (#408). message 가 null 이면 안내를 지운다 */
    public void recordCheckoutOutcome(Map<String, Object> summary, String externalRef, String message) {
        if (summary != null) {
            this.resultSummary = summary;
        }
        if (externalRef != null) {
            this.externalRef = externalRef;
        }
        this.errorMsg = trim(message);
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

    /** 일부만 접수됨 (#408): → PARTIALLY_SUCCEEDED. 확인된 성공 범위는 summary 에 남긴다 */
    public void partiallySucceed(String externalRef, Map<String, Object> summary, Instant now) {
        status = ExecutionStatus.PARTIALLY_SUCCEEDED;
        this.externalRef = externalRef;
        resultSummary = summary;
        errorMsg = null;
        resolvedAt = now;
    }

    /** 결과 요약을 남긴다 (#408) */
    public void recordResult(Map<String, Object> summary) {
        resultSummary = summary;
    }

    /** CHECKING 결과 조회 한 번 (#408): 횟수 + 1, 마지막 조회 시각. message 가 있으면 안내를 바꾼다 */
    public void recordCheck(Instant now, String message) {
        Map<String, Object> context = runtimeContext == null ? new HashMap<>() : new HashMap<>(runtimeContext);
        context.put("checkCount", checkCount() + 1);
        runtimeContext = context;
        lastCheckedAt = now;
        if (message != null) {
            errorMsg = trim(message);
        }
    }

    /** 사장님이 "다시 확인"을 눌러 자동 확인을 처음부터 다시 한다 (#408): 조회 횟수 0, 안내를 message 로 ("직접 확인" 안내가 남지 않게) */
    public void resetChecks(String message) {
        Map<String, Object> context = runtimeContext == null ? new HashMap<>() : new HashMap<>(runtimeContext);
        context.put("checkCount", 0);
        runtimeContext = context;
        lastCheckedAt = null;
        errorMsg = trim(message);
    }

    /** 끝내 결과를 모를 때 사장님이 직접 정함 (#408, UF-20): → MANUALLY_CLOSED */
    public void closeManually(String externalRef, String message, Instant now) {
        status = ExecutionStatus.MANUALLY_CLOSED;
        if (externalRef != null) {
            this.externalRef = externalRef;
        }
        errorMsg = trim(message);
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

    /** 결과를 모름 (시간 초과 · 연결 끊김 · 5xx): → CHECKING. 확인 전에는 다시 보내지 않는다 */
    public void markChecking(String message) {
        status = ExecutionStatus.CHECKING;
        errorMsg = trim(message);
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
