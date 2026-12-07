package com.nansogong.model;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.Enumerated;
import jakarta.persistence.EnumType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.Table;
import lombok.AccessLevel;
import lombok.Getter;
import lombok.NoArgsConstructor;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.Instant;
import java.util.List;

/**
 * 회원별 매출 AI 분석 설정 (agent_analysis_setting 표, #304). 회원 × 매장당 한 행.
 * 꺼 둔 분석 분류(AgentSalesAnalysisResult.AnalysisCategory 이름)를 담는다. 저장은 AgentAnalysisSettingRepository.upsert 로만 한다
 */
@Entity
@Table(name = "agent_analysis_setting")
@Getter
@NoArgsConstructor(access = AccessLevel.PROTECTED)
public class AgentAnalysisSetting {

    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "agent_analysis_setting_id")
    private Long id;

    @Column(nullable = false)
    private Long memberId;

    @Column(nullable = false)
    private Long storeId;

    @JdbcTypeCode(SqlTypes.ARRAY)
    @Column(nullable = false, columnDefinition = "varchar(30)[]")
    private List<String> disabledCategories;

    @Enumerated(EnumType.STRING)
    @Column(nullable = false, length = 30)
    private AgentAnalysisMode mode;

    @Column(nullable = false, insertable = false, updatable = false)
    private Instant createdAt;

    @Column(nullable = false, insertable = false, updatable = false)
    private Instant updatedAt;
}
