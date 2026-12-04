package com.nansogong.service;

import com.nansogong.common.AppProperties;
import com.nansogong.exception.IntegrationConnectException;
import org.junit.jupiter.api.Test;
import org.springframework.web.client.RestClient;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.verifyNoInteractions;
import static org.mockito.Mockito.when;

/** 토스 앱 키 설정 확인 (#351): 실제 주소에 키가 없으면 토스를 부르지 않고 503, 목업 주소는 키 없이도 부른다 */
class IntegrationTossPlaceClientTest {

    @Test
    void 실제_주소에_키가_없으면_토스를_부르지_않고_503() {
        RestClient toss = mock(RestClient.class);
        var client = new IntegrationTossPlaceClient(toss, JsonMapper.builder().build(),
                props("https://open-api.tossplace.com/api-public/openapi/v1", "", null));

        assertThatThrownBy(() -> client.checkMerchant("42"))
                .isInstanceOfSatisfying(IntegrationConnectException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(503);
                    assertThat(e.getCode()).isEqualTo("INTEGRATION_TOSS_NOT_CONFIGURED");
                });
        verifyNoInteractions(toss);
    }

    @Test
    void 실제_주소가_http면_키가_있어도_토스를_부르지_않고_503() {
        RestClient toss = mock(RestClient.class);
        var client = new IntegrationTossPlaceClient(toss, JsonMapper.builder().build(),
                props("http://open-api.tossplace.com/api-public/openapi/v1", "a", "b"));

        assertThatThrownBy(() -> client.checkMerchant("42"))
                .isInstanceOfSatisfying(IntegrationConnectException.class, e -> {
                    assertThat(e.getStatusCode().value()).isEqualTo(503);
                    assertThat(e.getCode()).isEqualTo("INTEGRATION_TOSS_NOT_CONFIGURED");
                });
        verifyNoInteractions(toss);
    }

    @Test
    void 목업_주소는_키가_없어도_설정된_것으로_본다() {
        assertThat(ext("http://localhost:8089/tossplace/api-public/openapi/v1", null, null).tossplaceConfigured()).isTrue();
        assertThat(ext("http://mock:8080/tossplace/api-public/openapi/v1", null, null).tossplaceMock()).isTrue();
        assertThat(ext("https://open-api.tossplace.com/api-public/openapi/v1", "a", " ").tossplaceConfigured()).isFalse();
        assertThat(ext("https://open-api.tossplace.com/api-public/openapi/v1", "a", "b").tossplaceConfigured()).isTrue();
        assertThat(ext("http://open-api.tossplace.com/api-public/openapi/v1", "a", "b").tossplaceConfigured()).isFalse();
        assertThat(ext("http://mock:8080/api-public/openapi/v1", "a", "b").tossplaceConfigured()).isFalse();      // 목업 경로가 아니면 http 는 이 PC 안만
        assertThat(ext("http://127.0.0.1:9999/api-public/openapi/v1", "a", "b").tossplaceConfigured()).isTrue(); // 테스트용 가짜 서버
    }

    private static AppProperties props(String baseUrl, String key, String secret) {
        AppProperties props = mock(AppProperties.class);
        when(props.external()).thenReturn(ext(baseUrl, key, secret));
        return props;
    }

    private static AppProperties.External ext(String baseUrl, String key, String secret) {
        return new AppProperties.External("k", "http://localhost/nts", "http://localhost/kma", "http://localhost/holiday",
                "http://localhost/naver", "mock", "mock", "http://localhost/pos", "http://localhost/supplier", "http://localhost/mydata",
                Duration.ofSeconds(3), Duration.ofSeconds(10), "http://localhost/kakao", null, null, "http://localhost/tour",
                baseUrl, key, secret, null);
    }
}
