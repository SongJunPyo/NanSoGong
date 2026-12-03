package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.exception.IntegrationConnectException;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.MediaType;
import org.springframework.stereotype.Service;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

/**
 * 토스플레이스 Open API (#351, docs.tossplace.com/reference/open-api/common.html). tossPlaceRestClient 를 쓴다 (앱 키 헤더는 거기서 붙인다).
 * 응답은 { resultType: SUCCESS, success } 또는 { resultType: FAIL, error: { errorCode, reason } }.
 * 토스 응답 원문 · 주소 · 키는 오류 메시지 · 로그에 넣지 않는다.
 * 매장 정보의 사업자번호 · 대표자 · 전화번호는 읽지 않는다 (저장 · 로그 · 응답 금지).
 */
@Service
public class IntegrationTossPlaceClient {

    private final RestClient toss;
    private final JsonMapper json;
    private final AppProperties.External ext;

    public IntegrationTossPlaceClient(@Qualifier("tossPlaceRestClient") RestClient toss, JsonMapper json, AppProperties props) {
        this.toss = toss;
        this.json = json;
        this.ext = props.external();
    }

    /**
     * 가맹점이 있고 우리 앱을 쓸 수 있는지 확인한다 (GET /merchants/{merchantId}).
     *
     * @throws IntegrationConnectException 403: 토스 403 (앱 사용 안 켬), 404: 토스 404 · 400 (없는 가맹점),
     *                                     503: 키 미설정 · 연결 실패 · 5xx · 401 · 429 · 응답 모양이 틀림
     */
    public void checkMerchant(String merchantId) {
        if (!ext.tossplaceConfigured()) {
            throw IntegrationConnectException.notConfigured();
        }
        byte[] body;
        try {
            body = toss.get().uri("/merchants/{merchantId}", merchantId)
                    .accept(MediaType.APPLICATION_JSON).retrieve().body(byte[].class);
        } catch (HttpClientErrorException e) {
            throw switch (e.getStatusCode().value()) {
                case 403 -> IntegrationConnectException.appNotEnabled();
                case 400, 404 -> IntegrationConnectException.merchantNotFound();
                default -> IntegrationConnectException.unavailable();   // 401(우리 키 문제) · 429 는 사장님이 고칠 수 없다
            };
        } catch (RestClientException e) {
            throw IntegrationConnectException.unavailable();
        }
        JsonNode merchant = success(body);
        JsonNode id = merchant.get("id");
        if (id == null || !id.isNumber() || !merchantId.equals(id.asString())) {
            throw IntegrationConnectException.unavailable();   // 다른 가맹점 정보가 오면 연결하지 않는다
        }
    }

    private JsonNode success(byte[] body) {
        if (body == null || body.length == 0) {
            throw IntegrationConnectException.unavailable();
        }
        JsonNode root;
        try {
            root = json.readTree(body);
        } catch (JacksonException e) {
            throw IntegrationConnectException.unavailable();
        }
        if (root == null || !root.isObject()) {
            throw IntegrationConnectException.unavailable();
        }
        JsonNode resultType = root.get("resultType");
        JsonNode success = root.get("success");
        if (resultType == null || !"SUCCESS".equals(resultType.asString()) || success == null || !success.isObject()) {
            throw IntegrationConnectException.unavailable();
        }
        return success;
    }
}
