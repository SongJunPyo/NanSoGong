package com.nansogong.repository;

import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionChangeSource;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.Instant;
import java.util.Collection;
import java.util.List;
import java.util.Optional;

public interface SuggestionRepository extends JpaRepository<Suggestion, Long> {

    /**
     * 같은 매장 · 업무 키의 제안 저장을 한 번에 하나씩 하도록 잠근다 (트랜잭션이 끝나면 저절로 풀림).
     * 행 잠금(FOR UPDATE)은 첫 버전처럼 잠글 행이 없을 때 막지 못해서 advisory lock 을 쓴다.
     * pg_advisory_xact_lock 은 void 를 돌려줘서 바깥에서 1 을 고른다.
     */
    @Query(value = "SELECT 1 FROM (SELECT pg_advisory_xact_lock(hashtextextended(CAST(:storeId AS text) || ':' || :workflowKey, 0))) AS l",
            nativeQuery = true)
    Integer lockWorkflow(@Param("storeId") Long storeId, @Param("workflowKey") String workflowKey);

    /** 같은 업무의 가장 최신 버전 */
    Optional<Suggestion> findFirstByStoreIdAndWorkflowKeyOrderByVersionDesc(Long storeId, String workflowKey);

    /** 같은 업무 · 유형의 모든 버전 (최근 것부터). 신메뉴 추천은 버전마다 다른 후보다 */
    List<Suggestion> findByStoreIdAndWorkflowKeyAndSuggestionTypeOrderByIdDesc(Long storeId, String workflowKey, SuggestionType suggestionType);

    /** 제안 행을 잠근다 (메뉴 추가하기를 동시에 눌러도 메뉴가 하나만 생기게) */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select s from Suggestion s where s.id = :id")
    Optional<Suggestion> findByIdForUpdate(@Param("id") Long id);

    /** 같은 업무에서 아직 결정 전인 버전들 (새 버전이 생기면 대체됨 처리) */
    List<Suggestion> findByStoreIdAndWorkflowKeyAndStatusIn(Long storeId, String workflowKey, Collection<SuggestionStatus> statuses);

    /** 매장의 한 유형 제안 중 상태가 맞는 것 (결정 전 재고 부족 알림 찾기) */
    List<Suggestion> findByStoreIdAndSuggestionTypeAndStatusIn(Long storeId, SuggestionType type, Collection<SuggestionStatus> statuses);

    /** 제안의 업무 키만 (엔티티를 읽지 않는다 → 업무 키 잠금 전에 옛 상태가 영속성 컨텍스트에 남지 않게, #194) */
    @Query("select s.workflowKey from Suggestion s where s.id = :id and s.storeId = :storeId and s.suggestionType = :type")
    Optional<String> findWorkflowKey(@Param("id") Long id, @Param("storeId") Long storeId, @Param("type") SuggestionType type);

    /**
     * 업무 키가 prefix 로 시작하고 상태가 맞는 제안의 업무 키들 (엔티티를 읽지 않는다 → 키마다 잠근 뒤 읽게).
     * 주간 재고 정비 알림이 지난주 결정 전 알림을 닫을 때 쓴다
     */
    @Query("select distinct s.workflowKey from Suggestion s where s.storeId = :storeId and s.suggestionType = :type "
            + "and s.status in :statuses and s.workflowKey like concat(:prefix, '%') order by s.workflowKey")
    List<String> findWorkflowKeysByPrefix(@Param("storeId") Long storeId, @Param("type") SuggestionType type,
                                          @Param("statuses") Collection<SuggestionStatus> statuses, @Param("prefix") String prefix);

    /** 이 유형 · 출처에서 가장 최근(번호가 큰) 제안 하나 (쿠폰 새 추천 업무 키) */
    Optional<Suggestion> findFirstByStoreIdAndSuggestionTypeAndChangeSourceOrderByIdDesc(Long storeId, SuggestionType type, SuggestionChangeSource changeSource);

    /** 업무 키가 prefix 로 시작하는 것 가운데 가장 최근 (발주 제안: 거래처별 업무 키, #305) */
    Optional<Suggestion> findFirstByStoreIdAndSuggestionTypeAndStatusInAndWorkflowKeyStartingWithOrderByIdDesc(
            Long storeId, SuggestionType type, Collection<SuggestionStatus> statuses, String workflowKeyPrefix);

    /**
     * 사장님 제안 목록: 긴급도(긴급 → 주의 → 일반) → 표시 순서(priority 작은 것부터) → 최근 것부터.
     * 업무 키가 excludedKeyPrefix 로 시작하는 제안은 뺀다: 메뉴 개선 추천(MenuImproveCheckService.WORKFLOW_KEY_PREFIX)은
     * 처리할 결정이 없어 검토 대기로 남기 때문 (메뉴 화면에서 본다)
     */
    @Query(value = """
            select s from Suggestion s
            where s.storeId = :storeId and s.suggestionType in :types and s.status in :statuses
              and s.workflowKey not like concat(:excludedKeyPrefix, '%')
            order by case s.urgency
                         when com.nansogong.model.SuggestionUrgency.URGENT then 0
                         when com.nansogong.model.SuggestionUrgency.WARNING then 1
                         else 2 end,
                     s.priority, s.createdAt desc, s.id desc
            """,
            countQuery = "select count(s) from Suggestion s where s.storeId = :storeId and s.suggestionType in :types and s.status in :statuses"
                    + " and s.workflowKey not like concat(:excludedKeyPrefix, '%')")
    Page<Suggestion> findForOwner(@Param("storeId") Long storeId, @Param("types") Collection<SuggestionType> types,
                                  @Param("statuses") Collection<SuggestionStatus> statuses,
                                  @Param("excludedKeyPrefix") String excludedKeyPrefix, Pageable pageable);

    /**
     * 그 유형 제안의 마지막 생성 · 변경 시각 (updated_at 은 만들 때도 채워진다). 상태는 가리지 않는다. 없으면 null.
     * 홈 AI 운영 분석의 자료 기준 시각 (#369): 분석 뒤 제안이 새로 생기거나 바뀌었는지(결정 포함) 본다.
     * 상태로 거르면 대기에서 빠진(승인 · 반려) 제안의 변경 시각이 사라져 최댓값이 과거로 돌아간다.
     * 업무 키가 excludedKeyPrefix 로 시작하는 제안(메뉴 개선 추천)은 뺀다: 분석 입력(findForOwner)에 없는 제안이 생겨도 오래됨이 되지 않게
     */
    @Query("select max(s.updatedAt) from Suggestion s where s.storeId = :storeId and s.suggestionType in :types"
            + " and s.workflowKey not like concat(:excludedKeyPrefix, '%')")
    Instant findLastChangedAt(@Param("storeId") Long storeId, @Param("types") Collection<SuggestionType> types,
                              @Param("excludedKeyPrefix") String excludedKeyPrefix);
}
