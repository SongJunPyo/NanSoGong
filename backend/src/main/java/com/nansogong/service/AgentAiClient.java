package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.util.LinkedHashMap;
import java.util.Map;

/**
 * Spring → Python AI 서비스의 작업 접수 (POST /jobs, #82). 응답 처리 기준은 Python 쪽과 맞춘 표를 따른다:
 * <ul>
 *   <li>202 새로 접수 · 200 같은 jobId · 같은 내용 재전송 → 접수됨</li>
 *   <li>400 · 401 · 409 → 다시 보내도 같다. 재시도 없이 실패 (코드는 응답의 code)</li>
 *   <li>503 · 그 밖의 5xx · 연결 실패 · 시간 초과 → 같은 jobId 로 다시 보내도 안전하다 (재시도 가능)</li>
 * </ul>
 * 주소 · 토큰이 비어 있으면 부르지 않고 AI_SERVICE_NOT_CONFIGURED.
 */
@Slf4j
@Component
public class AgentAiClient {

    static final String NOT_CONFIGURED = "AI_SERVICE_NOT_CONFIGURED";
    static final String UNAVAILABLE = "AI_SERVICE_UNAVAILABLE";

    private final RestClient ai;
    private final AppProperties.AiService props;
    private final JsonMapper jsonMapper;

    public AgentAiClient(@Qualifier("aiServiceRestClient") RestClient ai, AppProperties props, JsonMapper jsonMapper) {
        this.ai = ai;
        this.props = props.aiService();
        this.jsonMapper = jsonMapper;
    }

    /** 접수 결과. accepted 가 아니면 errorCode 가 있고, retryable 이면 같은 jobId 로 다시 보내도 된다 */
    public record Submit(boolean accepted, boolean retryable, String errorCode) {
        static Submit ok() { return new Submit(true, false, null); }
        static Submit fail(boolean retryable, String errorCode) { return new Submit(false, retryable, errorCode); }
    }

    /** 작업 하나를 Python 에 넘긴다: { jobId, jobType, workflowKey, input } */
    public Submit submit(AgentJob job, Map<String, Object> input) {
        if (!props.configured()) {
            return Submit.fail(false, NOT_CONFIGURED);
        }
        Map<String, Object> body = new LinkedHashMap<>();
        body.put("jobId", job.getId());
        body.put("jobType", job.getJobType().name());
        body.put("workflowKey", job.getWorkflowKey());
        body.put("input", input);
        // 이전 API가 모르는 단계 입력을 조용히 지우지 못하도록 별도 접수 경로를 쓴다.
        boolean stagedSales = job.getJobType() == AgentJobType.OPERATIONS_ANALYSIS && "SALES".equals(input.get("scope"))
                && ("DIAGNOSIS".equals(input.get("stage")) || "ACTIONS".equals(input.get("stage")));
        try {
            return ai.post().uri(stagedSales ? "/jobs/sales-staged" : "/jobs").contentType(MediaType.APPLICATION_JSON).body(body)
                    .exchange((request, response) -> {
                        int status = response.getStatusCode().value();
                        if (status == 200 || status == 202) {
                            return Submit.ok();
                        }
                        String code = errorCode(jsonMapper, response.getBody().readAllBytes(), status);
                        log.warn("AI 작업 접수 실패: jobId={} status={} code={}", job.getId(), status, code);
                        return Submit.fail(status >= 500, code);
                    });
        } catch (ResourceAccessException e) {   // 연결 실패 · 시간 초과
            log.warn("AI 서비스에 닿지 않음: jobId={} ({})", job.getId(), e.getClass().getSimpleName());
            return Submit.fail(true, UNAVAILABLE);
        } catch (RestClientException e) {
            log.warn("AI 작업 접수 중 오류: jobId={} ({})", job.getId(), e.getClass().getSimpleName());
            return Submit.fail(true, UNAVAILABLE);
        }
    }

    /** 응답 본문 { code, message } 의 code. 없거나 모양이 다르면 상태 코드로 만든다 (50자 안). 수요예측 클라이언트도 쓴다 */
    static String errorCode(JsonMapper jsonMapper, byte[] body, int status) {
        try {
            JsonNode code = jsonMapper.readTree(body).get("code");
            if (code != null && code.isString() && !code.asString().isBlank() && code.asString().length() <= 50) {
                return code.asString();
            }
        } catch (RuntimeException ignored) {
            // JSON 이 아님 (프록시 오류 화면 등)
        }
        return status >= 500 ? UNAVAILABLE : "AI_HTTP_" + status;
    }
}
