package com.nansogong.service;

import com.nansogong.common.AppProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.MediaType;
import org.springframework.http.client.JdkClientHttpRequestFactory;
import org.springframework.stereotype.Component;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

import java.net.http.HttpClient;
import java.time.Duration;
import java.util.Map;

/**
 * 실행기에 명령을 보낸다 (#408, contracts/executor 주고받기 "명령 받기"). POST {실행기}/commands, 헤더 X-Command-Token.
 * 202 = 받음, 400 · 401 = 다시 보내지 않음, 그 밖(연결 실패 · 5xx · 409 EXECUTOR_BUSY) = 다시 보낼 차례.
 * 실행기 주소가 비면 보내지 않고 다시 보낼 차례로 둔다. 토큰 · 본문은 로그에 남기지 않는다.
 */
@Slf4j
@Component
public class PurchaseExecutorClient {

    public enum Outcome { ACCEPTED, RETRY, REJECTED }

    private final RestClient rest;
    private final AppProperties.Purchase props;

    public PurchaseExecutorClient(RestClient.Builder builder, AppProperties props) {
        // HTTP/1.1 고정 (IntegrationMallClient 와 같은 이유: h2c 업그레이드를 끊는 서버가 있다). 실행기는 202 전에 Spring mall-session 을 부른다
        HttpClient http = HttpClient.newBuilder().version(HttpClient.Version.HTTP_1_1).connectTimeout(Duration.ofSeconds(3)).build();
        JdkClientHttpRequestFactory factory = new JdkClientHttpRequestFactory(http);
        factory.setReadTimeout(Duration.ofSeconds(10));
        this.rest = builder.clone().requestFactory(factory).build();
        this.props = props.purchase();
    }

    /** 실행기 주소가 있나 ([주문서 만들기]는 없으면 받지 않는다) */
    public boolean configured() {
        return props.executorConfigured();
    }

    public Outcome send(Map<String, Object> command, String commandToken) {
        if (!props.executorConfigured()) {
            return Outcome.RETRY;
        }
        int status;
        try {
            status = rest.post()
                    .uri(props.executorBaseUrl().replaceAll("/+$", "") + "/commands")
                    .contentType(MediaType.APPLICATION_JSON)
                    .header("X-Command-Token", commandToken)
                    .body(command)
                    .exchange((request, response) -> response.getStatusCode().value(), true);
        } catch (RestClientException e) {
            log.warn("실행기에 명령을 보내지 못함 commandId={} type={} ({})", command.get("commandId"), command.get("type"), e.getClass().getSimpleName());
            return Outcome.RETRY;
        }
        log.info("실행기 명령 응답 commandId={} type={} status={}", command.get("commandId"), command.get("type"), status);
        if (status == 202) {
            return Outcome.ACCEPTED;
        }
        return status == 400 || status == 401 ? Outcome.REJECTED : Outcome.RETRY;
    }
}
