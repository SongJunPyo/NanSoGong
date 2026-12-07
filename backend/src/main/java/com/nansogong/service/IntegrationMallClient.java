package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.common.AppProperties.Purchase.PartnerMall;
import com.nansogong.exception.IntegrationMallException;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import tools.jackson.core.JacksonException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.http.HttpClient;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.time.format.DateTimeParseException;
import java.util.Map;

/**
 * 데모 쇼핑몰 연결 토큰 교환 (#465, contracts/mall-connect). POST {serverUrl}/api/connect/token 에 code 와 비밀값을 보낸다.
 * 쇼핑몰마다 주소가 달라 기본 주소 없는 RestClient 를 쓴다. 응답 원문 · 토큰은 예외 · 로그에 넣지 않는다.
 */
@Component
public class IntegrationMallClient {

    /** 쇼핑몰이 발급한 연결 토큰. toString 은 토큰을 가린다 */
    public record MallTokenGrant(String accessToken, Instant expiresAt, String accountRef) {
        @Override
        public String toString() {
            return "MallTokenGrant[redacted]";
        }
    }

    private final RestClient rest;
    private final AppProperties.MallConnect props;
    private final JsonMapper json;

    public IntegrationMallClient(RestClient.Builder builder, AppProperties props, JsonMapper json) {
        // HTTP/1.1 고정: JDK 기본(HTTP/2)은 http 주소에 h2c 업그레이드를 보내는데, 데모 쇼핑몰(Next.js)은 그 연결을 끊는다
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(5));
        this.rest = builder.clone().requestFactory(factory).build();
        this.props = props.mallConnect();
        this.json = json;
    }

    /** 쇼핑몰 400 → codeRejected. 401 · 5xx · 연결 실패 · 모양 틀림 · 빈 값 → unavailable */
    public MallTokenGrant exchangeCode(PartnerMall mall, String code, String redirectUri) {
        Map<String, String> body = Map.of(
                "grantType", "authorization_code",
                "code", code,
                "redirectUri", redirectUri,
                "clientId", props.clientId(),
                "clientSecret", props.clientSecret());
        Reply reply;
        try {
            reply = rest.post()
                    .uri(mall.serverUrl() + "/api/connect/token")
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(body)
                    .exchange((request, response) -> new Reply(response.getStatusCode().value(),
                            new String(response.getBody().readAllBytes(), StandardCharsets.UTF_8)), true);
        } catch (RestClientException e) {
            throw IntegrationMallException.unavailable();
        }
        if (reply.status() == 400) {
            throw IntegrationMallException.codeRejected();
        }
        if (reply.status() != 200) {
            throw IntegrationMallException.unavailable();
        }
        return parse(reply.body());
    }

    private MallTokenGrant parse(String body) {
        try {
            JsonNode node = json.readTree(body);
            String accessToken = text(node, "accessToken");
            String expiresAt = text(node, "expiresAt");
            String accountRef = text(node, "accountRef");
            if (accessToken == null || expiresAt == null || accountRef == null || accountRef.length() > 100
                    || !"Bearer".equals(text(node, "tokenType"))) {
                throw IntegrationMallException.unavailable();
            }
            return new MallTokenGrant(accessToken, Instant.parse(expiresAt), accountRef);
        } catch (JacksonException | DateTimeParseException e) {
            throw IntegrationMallException.unavailable();
        }
    }

    private static String text(JsonNode node, String field) {
        JsonNode value = node == null ? null : node.get(field);
        return value != null && value.isString() && !value.asString().isBlank() ? value.asString() : null;
    }

    private record Reply(int status, String body) {}
}
