package com.nansogong.dto;

import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionChangeSource;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
import com.nansogong.model.SuggestionUrgency;

import java.time.Instant;
import java.time.LocalDate;
import java.util.Map;

/**
 * 운영 제안 한 버전 (화면용). 생성 맥락(generation_context) · 추적 번호는 서버 · AI 확인용이라 주지 않는다.
 *
 * @param payload  제안 내용. 모양은 제안 유형마다 다르다 (레시피 초안이면 RecipeDraft: menuName · lines · description)
 * @param evidence 근거. 레시피 초안이면 Spring 초안 검증 결과 (줄마다 itemId · 관리 단위 사용량)
 */
public record AgentSuggestionResponse(
        Long suggestionId,
        SuggestionType suggestionType,
        String workflowKey,
        int version,
        Long parentSuggestionId,
        SuggestionChangeSource changeSource,
        String changeReason,           // 사장님 수정 이유 · 재생성 요청 문구 (없으면 null). 화면이 변경 전후 비교에 같이 보여 준다 (#194)
        SuggestionStatus status,
        SuggestionUrgency urgency,
        int priority,
        String title,
        String summary,
        Map<String, Object> payload,
        Map<String, Object> evidence,
        LocalDate businessDate,
        Long addedMenuId,
        Instant createdAt,
        Instant updatedAt
) {
    public static AgentSuggestionResponse from(Suggestion s) {
        return new AgentSuggestionResponse(s.getId(), s.getSuggestionType(), s.getWorkflowKey(), s.getVersion(),
                s.getParentSuggestionId(), s.getChangeSource(), s.getChangeReason(), s.getStatus(), s.getUrgency(), s.getPriority(),
                s.getTitle(), s.getSummary(), s.getPayload(), s.getEvidence(), s.getBusinessDate(), s.getAddedMenuId(),
                s.getCreatedAt(), s.getUpdatedAt());
    }
}
