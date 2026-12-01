package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.service.AgentForecastService.ForecastResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Component;
import org.springframework.web.client.ResourceAccessException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;

/**
 * Spring → Python 수요예측 POST /forecast (#93). 바로 계산해서 돌려주는 API 라 접수 단계가 없다.
 * 모양 · 오류 코드는 contracts/forecast/README.md. 응답 처리 기준:
 * <ul>
 *   <li>200 → 응답을 읽어 돌려준다 (검증 · 저장은 AgentForecastService.saveForecasts)</li>
 *   <li>4xx → 요청 · 설정 문제라 다시 보내도 같다. 재시도 없이 실패 (코드는 응답의 code)</li>
 *   <li>5xx · 연결 실패 · 시간 초과 → 저장하지 않는 계산이라 다시 보내도 안전하다 (재시도 가능)</li>
 * </ul>
 * 주소 · 토큰이 비어 있으면 부르지 않고 AI_SERVICE_NOT_CONFIGURED. 로그에 판매량 · 본문을 넣지 않는다.
 */
@Slf4j
@Component
public class AgentForecastClient {

    static final String INVALID_RESPONSE = "AI_FORECAST_INVALID_RESPONSE";

    private final RestClient ai;
    private final AppProperties.AiService props;
    private final JsonMapper jsonMapper;

    public AgentForecastClient(@Qualifier("aiForecastRestClient") RestClient ai, AppProperties props, JsonMapper jsonMapper) {
        this.ai = ai;
        this.props = props.aiService();
        this.jsonMapper = jsonMapper;
    }

    /** 예측 요청 (forecast.request.json). menus 는 1개 이상, dailySales 는 historyFrom ~ historyTo 의 모든 날 */
    public record ForecastRequest(Long storeId, Instant dataAsOf, LocalDate historyFrom, LocalDate historyTo,
                                  LocalDate targetFrom, LocalDate targetTo, List<MenuSales> menus) {}

    public record MenuSales(Long menuId, List<DailySales> dailySales) {}

    /** qty: 판매 수량 − 취소 수량. null = 그날 판매 기록을 받지 못함 (0 과 다르다) */
    public record DailySales(LocalDate date, Integer qty) {}

    /** 호출 결과. response 가 없으면 errorCode 가 있고, retryable 이면 같은 요청을 다시 보내도 된다 */
    public record Result(ForecastResponse response, boolean retryable, String errorCode) {
        public boolean ok() {
            return response != null;
        }

        static Result fail(boolean retryable, String errorCode) {
            return new Result(null, retryable, errorCode);
        }
    }

    public Result forecast(ForecastRequest request) {
        if (!props.configured()) {
            return Result.fail(false, AgentAiClient.NOT_CONFIGURED);
        }
        Long storeId = request.storeId();
        try {
            return ai.post().uri("/forecast").contentType(MediaType.APPLICATION_JSON).body(request)
                    .exchange((req, response) -> {
                        int status = response.getStatusCode().value();
                        byte[] body = response.getBody().readAllBytes();
                        if (status == 200) {
                            return read(body, storeId);
                        }
                        String code = errorCode(body, status);
                        log.warn("수요 예측 호출 실패: storeId={} status={} code={}", storeId, status, code);
                        return Result.fail(status >= 500, code);
                    });
        } catch (ResourceAccessException e) {   // 연결 실패 · 시간 초과
            log.warn("AI 서비스에 닿지 않음 (수요 예측): storeId={} ({})", storeId, e.getClass().getSimpleName());
            return Result.fail(true, AgentAiClient.UNAVAILABLE);
        } catch (RestClientException e) {
            log.warn("수요 예측 호출 중 오류: storeId={} ({})", storeId, e.getClass().getSimpleName());
            return Result.fail(true, AgentAiClient.UNAVAILABLE);
        }
    }

    /** 200 본문을 응답으로 읽는다. 읽을 수 없으면 같은 입력이면 같게 실패하므로 재시도하지 않는다 */
    private Result read(byte[] body, Long storeId) {
        String error;
        try {
            ForecastResponse parsed = jsonMapper.readValue(body, ForecastResponse.class);
            if (parsed != null) {
                return new Result(parsed, false, null);
            }
            error = "null";   // 본문이 JSON null
        } catch (RuntimeException e) {
            error = e.getClass().getSimpleName();
        }
        log.warn("수요 예측 응답을 읽지 못함: storeId={} ({})", storeId, error);
        return Result.fail(false, INVALID_RESPONSE);
    }

    /** 응답 본문 { code, message } 의 code. 없거나 모양이 다르면 상태 코드로 만든다 (AgentAiClient 와 같은 규칙) */
    private String errorCode(byte[] body, int status) {
        try {
            JsonNode code = jsonMapper.readTree(body).get("code");
            if (code != null && code.isString() && !code.asString().isBlank() && code.asString().length() <= 50) {
                return code.asString();
            }
        } catch (RuntimeException ignored) {
            // JSON 이 아님 (프록시 오류 화면 등)
        }
        return status >= 500 ? AgentAiClient.UNAVAILABLE : "AI_HTTP_" + status;
    }
}
