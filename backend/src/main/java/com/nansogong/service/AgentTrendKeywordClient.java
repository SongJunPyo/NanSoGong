package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.dto.AgentTrendKeywordsResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.Map;

/**
 * Spring → Python 카페 트렌드 키워드 POST /trend-keywords (#441). 바로 답하는 API 라 접수 단계가 없다.
 * 모양 · 오류 코드는 contracts/trend-keywords/README.md. 웹 검색까지 해서 응답이 몇 분 걸릴 수 있어
 * 응답 제한 시간이 긴 aiTrendRestClient(app.ai-service.trend-read-timeout)를 쓴다.
 * <ul>
 *   <li>200 → 응답을 읽어 모양(baseDate · 키워드 1개 이상)을 확인하고 본문을 그대로 돌려준다 (보관은 AgentTrendKeywordService)</li>
 *   <li>그 밖의 상태 · 연결 실패 · 시간 초과 → 실패. 부를 때마다 요금이 나가서 여기서 다시 부르지 않는다 (다음 정기 작업이 다시 부른다)</li>
 * </ul>
 * 주소 · 토큰이 비어 있으면 부르지 않는다. 로그에 키워드 · 근거 글을 넣지 않는다.
 */
@Slf4j
@Component
public class AgentTrendKeywordClient {

    static final String INVALID_RESPONSE = "AI_TREND_INVALID_RESPONSE";

    private final RestClient ai;
    private final AppProperties.AiService props;
    private final JsonMapper jsonMapper;

    public AgentTrendKeywordClient(@Qualifier("aiTrendRestClient") RestClient ai, AppProperties props, JsonMapper jsonMapper) {
        this.ai = ai;
        this.props = props.aiService();
        this.jsonMapper = jsonMapper;
    }

    /** 호출 결과. 성공이면 json 이 응답 본문 그대로, 실패면 errorCode */
    public record Result(String json, String errorCode) {
        public boolean ok() {
            return json != null;
        }

        static Result fail(String errorCode) {
            return new Result(null, errorCode);
        }
    }

    /** baseDate = 한국 날짜. 최근 2주 = baseDate 까지 14일 */
    public Result fetch(LocalDate baseDate) {
        if (!props.configured()) {
            return Result.fail(AgentAiClient.NOT_CONFIGURED);
        }
        try {
            return ai.post().uri("/trend-keywords").contentType(MediaType.APPLICATION_JSON)
                    .body(Map.of("baseDate", baseDate.toString()))
                    .exchange((req, response) -> {
                        int status = response.getStatusCode().value();
                        byte[] body = response.getBody().readAllBytes();
                        if (status == 200) {
                            return read(body);
                        }
                        String code = AgentAiClient.errorCode(jsonMapper, body, status);
                        log.warn("트렌드 키워드 호출 실패: status={} code={}", status, code);
                        return Result.fail(code);
                    });
        } catch (ResourceAccessException e) {   // 연결 실패 · 시간 초과
            log.warn("AI 서비스에 닿지 않음 (트렌드 키워드): {}", e.getClass().getSimpleName());
            return Result.fail(AgentAiClient.UNAVAILABLE);
        } catch (RestClientException e) {
            log.warn("트렌드 키워드 호출 중 오류: {}", e.getClass().getSimpleName());
            return Result.fail(AgentAiClient.UNAVAILABLE);
        }
    }

    /** 200 본문을 화면 모양으로 읽어 본다. 기준일이 없거나 키워드가 0개면 보관하지 않는다 */
    private Result read(byte[] body) {
        String error;
        try {
            AgentTrendKeywordsResponse parsed = jsonMapper.readValue(body, AgentTrendKeywordsResponse.class);
            if (parsed != null && parsed.baseDate() != null && parsed.keywords() != null && !parsed.keywords().isEmpty()) {
                return new Result(new String(body, StandardCharsets.UTF_8), null);
            }
            error = "empty";
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName();
        }
        log.warn("트렌드 키워드 응답을 읽지 못함 ({})", error);
        return Result.fail(INVALID_RESPONSE);
    }
}
