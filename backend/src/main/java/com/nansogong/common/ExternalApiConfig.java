package com.nansogong.common;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.http.client.SimpleClientHttpRequestFactory;
import org.springframework.web.client.RestClient;

// 🌐 외부 API 호출용 RestClient 를 서비스별로 하나씩 만들어 둔다
// 주소 · 타임아웃 · 인증 헤더는 여기서 한 번만 정한다 → 각 도메인 코드는 경로만 적으면 된다
// 로컬은 목업(mock, 8089), AWS 는 진짜 주소 (application.yml / application-aws.yml 의 app.external)
// 빈 이름 = 메서드 이름. 사용 예)
//   public WeatherClient(@Qualifier("kmaRestClient") RestClient kma, AppProperties props) { ... }
//   kma.get().uri(u -> u.path("/getVilageFcst").queryParam("serviceKey", key)...build()).retrieve().body(KmaResponse.class);
@Configuration
public class ExternalApiConfig {

    private final AppProperties.External ext;
    private final AppProperties.Sens sens;
    private final AppProperties.AiService ai;
    private final RestClient.Builder builder;

    public ExternalApiConfig(AppProperties props, RestClient.Builder builder) {
        this.ext = props.external();
        this.sens = props.sens();
        this.ai = props.aiService();
        // 연결 3초 · 응답 10초가 넘으면 예외 → 호출한 쪽에서 '결과 확인 중' 으로 처리한다 (구현-6-6)
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(ext.connectTimeout());
        factory.setReadTimeout(ext.readTimeout());
        this.builder = builder.requestFactory(factory);
    }

    @Bean       // 국세청 사업자 진위확인 · 상태조회 (구현-1-2)
    RestClient ntsRestClient() {
        return builder.clone().baseUrl(ext.ntsBaseUrl()).build();
    }

    @Bean
    RestClient sensRestClient() {
        return builder.clone().baseUrl(sens.baseUrl()).build();
    }

    @Bean       // 기상청 단기예보 (구현-1-13)
    RestClient kmaRestClient() {
        return builder.clone().baseUrl(ext.kmaBaseUrl()).build();
    }

    @Bean
    RestClient kakaoRestClient() {
        // 목업의 요청 기록·로그에 실제 키가 남지 않게 가짜 키만 전달한다.
        String key = ext.kakaoMock() ? "mock-key" : java.util.Objects.toString(ext.kakaoRestApiKey(), "");
        return builder.clone().baseUrl(ext.kakaoBaseUrl())
                .defaultHeader("Authorization", "KakaoAK " + key).build();
    }

    @Bean   // 특일 정보 (구현-2-5)
    RestClient holidayRestClient() {
        return builder.clone().baseUrl(ext.holidayBaseUrl()).build();
    }

    @Bean   // 매장 주변 축제·행사 (구현-2-5)
    RestClient tourRestClient() {
        return builder.clone().baseUrl(ext.tourBaseUrl()).build();
    }

    @Bean  // 네이버 데이터랩 검색어 트렌드 (구현-4-5)
    RestClient naverDatalabRestClient() {
        // 실제 키가 설정돼 있어도 목업 요청 기록에는 가짜 인증 정보만 남긴다.
        String clientId = ext.naverMock() ? "mock-id" : ext.naverClientId();
        String clientSecret = ext.naverMock() ? "mock-secret" : ext.naverClientSecret();
        return builder.clone().baseUrl(ext.naverDatalabBaseUrl())
                .defaultHeader("X-NCP-APIGW-API-KEY-ID", clientId)
                .defaultHeader("X-NCP-APIGW-API-KEY", clientSecret)
                .build();
    }

    @Bean       // POS (구현-1-7, 1-9, 1-14, 쿠폰 등록)
    RestClient posRestClient() {
        return builder.clone().baseUrl(ext.posBaseUrl()).build();
    }

    @Bean   // 토스플레이스 Open API (#351 연동 연결, #344 메뉴, #352 판매). 시뮬레이터용 posRestClient 와 따로 둔다
    RestClient tossPlaceRestClient() {
        // 목업 요청 기록에는 가짜 키만 남긴다. 키가 비어 있으면 부르는 쪽이 tossplaceConfigured() 를 보고 먼저 막는다 (503)
        String accessKey = ext.tossplaceMock() ? "mock-access-key" : java.util.Objects.toString(ext.tossplaceAccessKey(), "");
        String secretKey = ext.tossplaceMock() ? "mock-secret-key" : java.util.Objects.toString(ext.tossplaceAccessSecret(), "");
        return builder.clone().baseUrl(ext.tossplaceBaseUrl())
                .defaultHeader("x-access-key", accessKey)
                .defaultHeader("x-secret-key", secretKey)
                .build();
    }

    @Bean  // 가상 거래처 (구현-1-10, 3-9, 3-11, 3-14)
    RestClient supplierRestClient() {
        return builder.clone().baseUrl(ext.supplierBaseUrl()).build();
    }

    @Bean  // 목업 쇼핑몰 (발주 제안 상품 확인, #305). 실행기 연결 전 임시로 Spring 이 직접 조회한다. 주소가 비면 부르는 쪽이 막는다
    RestClient shopRestClient() {
        RestClient.Builder b = builder.clone();
        if (ext.shopBaseUrl() != null && !ext.shopBaseUrl().isBlank()) {
            b.baseUrl(ext.shopBaseUrl());
        }
        return b.build();
    }

    @Bean    // 마이데이터 (구현-1-8)
    RestClient mydataRestClient() {
        return builder.clone().baseUrl(ext.mydataBaseUrl()).build();
    }

    // 🧠 Spring → Python AI 서비스 (ai-api, #82). 주소 · 토큰이 비어 있으면 부르는 쪽이 app.ai-service 를 보고 먼저 막는다 (503)
    //    토큰은 X-Internal-Token 헤더 (Python app/security.py). INTERNAL_API_TOKEN(Python → Spring)과 다른 값

    @Bean   // AI 작업 접수 POST /jobs (레시피 초안 등). 접수만 하고 바로 답해서 다른 외부 API 와 같은 제한 시간
    RestClient aiServiceRestClient() {
        return aiBuilder(builder.clone()).build();
    }

    @Bean   // 수요예측 POST /forecast (#100). 바로 계산해서 돌려주므로 응답 제한 시간만 길게 (app.ai-service.forecast-read-timeout)
    RestClient aiForecastRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(ext.connectTimeout());
        factory.setReadTimeout(ai.forecastReadTimeout());
        return aiBuilder(builder.clone().requestFactory(factory)).build();
    }

    @Bean   // 카페 트렌드 키워드 POST /trend-keywords (#441). 웹 검색까지 해서 최악 약 9분이라 응답을 오래 기다린다 (app.ai-service.trend-read-timeout)
    RestClient aiTrendRestClient() {
        SimpleClientHttpRequestFactory factory = new SimpleClientHttpRequestFactory();
        factory.setConnectTimeout(ext.connectTimeout());
        factory.setReadTimeout(ai.trendReadTimeout());
        return aiBuilder(builder.clone().requestFactory(factory)).build();
    }

    private RestClient.Builder aiBuilder(RestClient.Builder b) {
        if (ai.configured()) {
            b.baseUrl(ai.baseUrl()).defaultHeader("X-Internal-Token", ai.token());
        }
        return b;
    }
}
