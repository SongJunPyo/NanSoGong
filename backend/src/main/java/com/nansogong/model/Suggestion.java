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
import java.time.LocalDate;
import java.util.Map;

/**
 * 운영 제안의 한 버전 (suggestion 표). 같은 업무(workflow_key)의 버전은 1부터 늘어난다.
 * 승인 대상은 특정 버전이고, 승인된 payload 는 덮어쓰지 않는다 (바뀌면 새 버전).
 */
@Entity
@Table(name = "suggestion")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Suggestion {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "suggestion_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    @Column(nullable = false, length = 64)
    private String workflowKey;

    @Column(nullable = false)
    private int version;

    private Long parentSuggestionId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SuggestionChangeSource changeSource;

    @Column(length = 500)
    private String changeReason;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SuggestionType suggestionType;

    @Enumerated(EnumType.STRING)
    @Column(name = "urgency_level", nullable = false, length = 10)
    private SuggestionUrgency urgency;

    @Column(nullable = false)
    private int priority;

    @Column(nullable = false, length = 200)
    private String title;

    @Column(length = 500)
    private String summary;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, Object> payload;

    @JdbcTypeCode(SqlTypes.JSON)
    @Column(nullable = false)
    private Map<String, Object> evidence;

    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> generationContext;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 20)
    private SuggestionStatus status;

    @Column(nullable = false)
    private LocalDate businessDate;

    @Column(length = 64)
    private String langsmithTraceId;

    private Long addedMenuId;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    @UpdateTimestamp
    @Column(nullable = false)
    private Instant updatedAt;

    /** AI 가 만든 새 버전 (검토 대기) */
    public static Suggestion createByAi(Long storeId, String workflowKey, int version, Long parentSuggestionId,
                                        SuggestionType type, int priority, String title, String summary,
                                        Map<String, Object> payload, Map<String, Object> evidence,
                                        Map<String, Object> generationContext, LocalDate businessDate, String langsmithTraceId) {
        Suggestion s = new Suggestion();
        s.storeId = storeId;
        s.workflowKey = workflowKey;
        s.version = version;
        s.parentSuggestionId = parentSuggestionId;
        s.changeSource = SuggestionChangeSource.AI_GENERATED;
        s.suggestionType = type;
        s.urgency = SuggestionUrgency.NORMAL;
        s.priority = priority;
        s.title = title;
        s.summary = summary;
        s.payload = payload;
        s.evidence = evidence;
        s.generationContext = generationContext;
        s.status = SuggestionStatus.PENDING;
        s.businessDate = businessDate;
        s.langsmithTraceId = langsmithTraceId;
        return s;
    }

    /**
     * 서버 규칙이 만든 새 버전 (검토 대기). 재고 부족 알림(#142)처럼 LLM 없이 서버가 판단한 제안.
     * change_source 에 서버 규칙용 값이 없어 첫 버전은 AI_GENERATED, 이후 버전은 REANALYZED 로 둔다 (evidence 에 서버 규칙이라고 적는다)
     */
    public static Suggestion createByRule(Long storeId, String workflowKey, int version, Long parentSuggestionId,
                                          SuggestionType type, SuggestionUrgency urgency, int priority, String title, String summary,
                                          Map<String, Object> payload, Map<String, Object> evidence, LocalDate businessDate) {
        Suggestion s = createByAi(storeId, workflowKey, version, parentSuggestionId, type, priority, title, summary,
                payload, evidence, null, businessDate, null);
        s.changeSource = version == 1 ? SuggestionChangeSource.AI_GENERATED : SuggestionChangeSource.REANALYZED;
        s.urgency = urgency;
        return s;
    }

    /** 아직 결정 전인 버전이면 만료 처리 (재고 부족이 풀린 알림 등). 결정된 버전은 그대로 둔다 */
    public void expireIfUndecided() {
        if (status == SuggestionStatus.PENDING || status == SuggestionStatus.ON_HOLD || status == SuggestionStatus.NEEDS_FIX) {
            status = SuggestionStatus.EXPIRED;
        }
    }

    /** 아직 결정 전인 버전이면 확인 완료 처리 (메뉴 제안을 레시피 저장 · 메뉴 추가에 썼다). 대체 · 만료 등 다른 상태는 그대로 둔다 */
    public void acknowledgeIfUndecided() {
        if (status == SuggestionStatus.PENDING || status == SuggestionStatus.ON_HOLD || status == SuggestionStatus.NEEDS_FIX) {
            status = SuggestionStatus.ACKNOWLEDGED;
        }
    }

    /** 이 메뉴 제안으로 앱 메뉴를 추가했다 (신메뉴 추천 '메뉴 추가하기', #133). 한 제안에 한 번만: 이미 있으면 부르는 쪽이 막는다 */
    public void markMenuAdded(Long menuId) {
        this.addedMenuId = menuId;
    }

    /**
     * 사장님이 조건을 직접 고친 새 버전 (검토 대기, #194). AI 를 거치지 않으므로 생성 맥락 · 추적 번호가 없다.
     * 서버 재검증을 통과한 내용만 이 메서드로 저장한다 (부르는 쪽이 검증한다)
     */
    public static Suggestion createByOwner(Long storeId, String workflowKey, int version, Long parentSuggestionId,
                                           SuggestionType type, int priority, String title, String summary,
                                           Map<String, Object> payload, Map<String, Object> evidence,
                                           LocalDate businessDate, String changeReason) {
        Suggestion s = createByAi(storeId, workflowKey, version, parentSuggestionId, type, priority, title, summary,
                payload, evidence, null, businessDate, null);
        s.changeSource = SuggestionChangeSource.OWNER_EDITED;
        s.changeReason = changeReason;
        return s;
    }

    /**
     * AI 없이 서버가 계산해 만든 버전 (단골 가게 발주 제안, #423). 생성 맥락 · 추적 번호가 없다.
     * regenerated = 사장님 재생성 요청으로 다시 계산한 버전이면 REGENERATE_REQUESTED, 아니면 SYSTEM_GENERATED
     */
    public static Suggestion createBySystem(Long storeId, String workflowKey, int version, Long parentSuggestionId,
                                            SuggestionType type, int priority, String title, String summary,
                                            Map<String, Object> payload, Map<String, Object> evidence,
                                            LocalDate businessDate, boolean regenerated) {
        Suggestion s = createByAi(storeId, workflowKey, version, parentSuggestionId, type, priority, title, summary,
                payload, evidence, null, businessDate, null);
        s.changeSource = regenerated ? SuggestionChangeSource.REGENERATE_REQUESTED : SuggestionChangeSource.SYSTEM_GENERATED;
        return s;
    }

    /** 방금 만든 AI 버전이 사장님 재생성 요청(#195)으로 만든 것임을 남긴다. 요청 문구가 change_reason 이 된다 */
    public void markRegenerated(String request) {
        this.changeSource = SuggestionChangeSource.REGENERATE_REQUESTED;
        this.changeReason = request;
    }

    /**
     * 방금 만든 AI 버전을 보완 필요(NEEDS_FIX)로 둔다 (#151 쿠폰 제안 보류: 사전 점검 · 검증 실패).
     * 승인할 수 없는 상태다. 막 만든 검토 대기(PENDING) 버전에만 쓴다
     */
    public void markNeedsFix() {
        if (status != SuggestionStatus.PENDING) {
            throw new IllegalStateException("검토 대기 버전만 보완 필요로 둘 수 있습니다: " + status);
        }
        status = SuggestionStatus.NEEDS_FIX;
    }

    /**
     * 사장님 결정을 반영한다 (#226). 검토 대기 · 보류 버전만 결정할 수 있다 (보류는 결정이 아니라 다시 결정할 수 있다, #192).
     * 상태 · 최신 버전 확인은 부르는 쪽(ApprovalService)이 업무 키를 잠근 뒤 한다
     */
    public void decide(ApprovalDecision decision) {
        if (status != SuggestionStatus.PENDING && status != SuggestionStatus.ON_HOLD) {
            throw new IllegalStateException("검토 대기 · 보류 버전만 결정할 수 있습니다: " + status);
        }
        status = decision.suggestionStatus();
    }

    /** 알림을 확인했다 (재고 부족 알림, #404). decide 와 같이 검토 대기 · 보류 버전만, 최신 버전 확인은 부르는 쪽이 업무 키를 잠근 뒤 한다 */
    public void acknowledge() {
        if (status != SuggestionStatus.PENDING && status != SuggestionStatus.ON_HOLD) {
            throw new IllegalStateException("검토 대기 · 보류 버전만 확인할 수 있습니다: " + status);
        }
        status = SuggestionStatus.ACKNOWLEDGED;
    }

    /** 아직 결정 전인 버전이면 새 버전으로 대체됨 처리 (승인 · 반려 등 결정된 버전은 그대로 둔다) */
    public void supersedeIfUndecided() {
        if (status == SuggestionStatus.PENDING || status == SuggestionStatus.ON_HOLD || status == SuggestionStatus.NEEDS_FIX) {
            status = SuggestionStatus.SUPERSEDED;
        }
    }
}
