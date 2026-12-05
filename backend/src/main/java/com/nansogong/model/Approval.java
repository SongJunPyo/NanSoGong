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
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.Map;

/** 제안 한 버전에 대한 사장님 결정 (approval 표). 결정마다 한 행을 남긴다 (보류 뒤 승인이면 두 행) */
@Entity
@Table(name = "approval")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class Approval {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "approval_id")
    private Long id;

    @Column(nullable = false)
    private Long storeId;

    /** 직접 만든 쿠폰의 최종 확인은 AI 제안 없이 승인한다. */
    private Long suggestionId;

    @Column(name = "decided_by_member_id", nullable = false)
    private Long decidedByMemberId;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 10)
    private ApprovalDecision decision;

    @Column(length = 500)
    private String reason;

    /** 승인한 범위 사본 (승인이면 그 버전의 payload). 실행 직전 현재 조건과 대조한다 */
    @JdbcTypeCode(SqlTypes.JSON)
    private Map<String, Object> approvedScope;

    @Column(nullable = false)
    private Instant decidedAt;

    @CreationTimestamp
    @Column(nullable = false, updatable = false)
    private Instant createdAt;

    public static Approval create(Long storeId, Long suggestionId, Long memberId, ApprovalDecision decision, String reason,
                                  Map<String, Object> approvedScope, Instant decidedAt) {
        Approval a = new Approval();
        a.storeId = storeId;
        a.suggestionId = suggestionId;
        a.decidedByMemberId = memberId;
        a.decision = decision;
        a.reason = reason;
        a.approvedScope = approvedScope;
        a.decidedAt = decidedAt;
        return a;
    }
}
