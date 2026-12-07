package com.nansogong.repository;

import com.nansogong.model.AgentAnalysisSetting;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.Optional;

public interface AgentAnalysisSettingRepository extends JpaRepository<AgentAnalysisSetting, Long> {

    Optional<AgentAnalysisSetting> findByMemberIdAndStoreId(Long memberId, Long storeId);

    /**
     * 꺼 둔 분류 저장: 없으면 넣고 있으면 바꾼다. 첫 저장을 동시에 해도 (member_id, store_id) UNIQUE 충돌이 나지 않는다.
     * categories 는 PostgreSQL 배열 글자 ({COST_LABOR,PROMOTION}). 분류 enum 이름만 넣는다
     */
    @Modifying(clearAutomatically = true, flushAutomatically = true)
    @Query(value = """
            INSERT INTO agent_analysis_setting (member_id, store_id, disabled_categories, mode)
            VALUES (:memberId, :storeId, CAST(:categories AS varchar(30)[]), :mode)
            ON CONFLICT (member_id, store_id) DO UPDATE SET disabled_categories = EXCLUDED.disabled_categories, mode = EXCLUDED.mode, updated_at = now()
            """, nativeQuery = true)
    void upsert(@Param("memberId") Long memberId, @Param("storeId") Long storeId, @Param("categories") String categories, @Param("mode") String mode);
}
