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
import java.time.format.DateTimeParseException;
import java.util.HashMap;
import java.util.Map;
import java.util.Optional;

/**
 * POS · 공급처 · 금융 연동 (integration 표). 인증값 원문은 DB 에 넣지 않고 auth_ref(참조 이름)만 둔다.
 * sync_state.order.completeThrough 는 판매를 빠짐없이 받은 마지막 한국 날짜다 (#296).
 * 다른 수집 종류와 order 안의 나머지 상태는 보존한다. data_scope · capabilities 는 아직 매핑하지 않는다.
 * DynamicUpdate: 다른 칸을 수정할 때 그사이 커밋된 sync_state를 읽어 둔 옛 값으로 덮어쓰지 않는다.
 */
@Entity
@Table(name = "integration")
@DynamicUpdate
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Integration {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "integration_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IntegrationProvider provider;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private IntegrationStatus status;

    @Column(length = 100)
    private String externalStoreId;

    @Column(length = 100)
    private String externalUserRef;

    @Column(nullable = false)
    private String authRef;

    private Instant tokenExpiresAt;

    @Column(nullable = false)
    private Instant connectedAt;

    private Instant disconnectedAt;

    private Instant lastSyncedAt;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false, columnDefinition = "jsonb")
    private Map<String, Object> syncState = new HashMap<>();

    @Column(columnDefinition = "text")
    private String lastError;

    /** 토스 POS 플러그인 키의 SHA-256 16진수 (#393). 원문은 저장하지 않는다 */
    @Column(length = 64)
    private String pluginKeyHash;

    private Instant pluginKeyIssuedAt;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** 완료일이 없거나 날짜 모양이 잘못됐으면 모르는 것으로 본다. 동기화 시각으로 추정하지 않는다 */
    public Optional<LocalDate> salesCompleteThrough() {
        if (syncState == null || !(syncState.get("order") instanceof Map<?, ?> order)
                || !(order.get("completeThrough") instanceof String date)) {
            return Optional.empty();
        }
        try {
            return Optional.of(LocalDate.parse(date));
        } catch (DateTimeParseException e) {
            return Optional.empty();
        }
    }

    /** 연동 서비스가 완료일을 검증하고 행을 잠근 뒤 부른다. 다른 수집 상태 · order의 다른 키는 그대로 둔다 */
    public void recordSalesCompleteThrough(LocalDate completeThrough) {
        Map<String, Object> next = syncState == null ? new HashMap<>() : new HashMap<>(syncState);
        Map<String, Object> order = new HashMap<>();
        if (next.get("order") instanceof Map<?, ?> previous) {
            previous.forEach((key, value) -> order.put((String) key, value));
        }
        order.put("completeThrough", completeThrough.toString());
        next.put("order", order);
        syncState = next;
    }

    /**
     * 해제한 연동을 같은 매장이 다시 연결한다 (#351). 같은 행을 살려서 지난 판매 · POS 메뉴 연결이 같은 integration_id 로 이어진다.
     * 오류 · 동기화 기록(last_error, sync_state, last_synced_at)은 그대로 둔다
     */
    public void reconnect() {
        status = IntegrationStatus.CONNECTED;
        connectedAt = Instant.now();
        disconnectedAt = null;
    }

    /** 연결 해제 (#351). 행 · 지난 판매는 지우지 않는다. 이미 해제했으면 그대로 */
    public void disconnect() {
        if (status == IntegrationStatus.DISCONNECTED) {
            return;
        }
        status = IntegrationStatus.DISCONNECTED;
        disconnectedAt = Instant.now();
        pluginKeyHash = null;           // 해제한 매장의 플러그인은 더 부를 수 없다. 다시 연결하면 새로 발급한다
        pluginKeyIssuedAt = null;
    }

    /** 플러그인 키 발급 · 다시 발급 (#393). 전에 발급한 키는 더 쓸 수 없다 */
    public void issuePluginKey(String keyHash, Instant now) {
        pluginKeyHash = keyHash;
        pluginKeyIssuedAt = now;
    }

    /**
     * 제휴 쇼핑몰 연결 (#465). external_store_id = {mallKey}:store:{storeId} 라 UNIQUE (provider, external_store_id) 가
     * 매장 · 쇼핑몰당 연결 하나를 지킨다. 토큰 원문은 Redis 에만 두고 여기에는 그 위치(authRef)만 둔다.
     */
    public static Integration connectMall(Long storeId, String mallKey, String authRef, String accountRef, Instant tokenExpiresAt) {
        Integration integration = connect(storeId, IntegrationProvider.SUPPLIER, mallExternalStoreId(storeId, mallKey), authRef);
        integration.externalUserRef = accountRef;
        integration.tokenExpiresAt = tokenExpiresAt;
        return integration;
    }

    public static String mallExternalStoreId(Long storeId, String mallKey) {
        return mallKey + ":store:" + storeId;
    }

    /** 쇼핑몰 다시 연결 (#465). 같은 행을 살려 integration_id 를 유지한다 */
    public void reconnectMall(String accountRef, Instant tokenExpiresAt) {
        reconnect();
        externalUserRef = accountRef;
        this.tokenExpiresAt = tokenExpiresAt;
        lastError = null;
    }

    /** 연결 토큰 만료 · 사라짐 → 다시 연결이 필요하다 (db.md: 재인증이 필요하면 EXPIRED). 연결 중일 때만 바꾼다 */
    public void markExpired() {
        if (status == IntegrationStatus.CONNECTED) {
            status = IntegrationStatus.EXPIRED;
        }
    }

    /** 연동 등록 (POS 연결 등) */
    public static Integration connect(Long storeId, IntegrationProvider provider, String externalStoreId, String authRef) {
        Integration integration = new Integration();
        integration.storeId = storeId;
        integration.provider = provider;
        integration.externalStoreId = externalStoreId;
        integration.authRef = authRef;
        integration.status = IntegrationStatus.CONNECTED;
        integration.connectedAt = Instant.now();
        return integration;
    }
}
