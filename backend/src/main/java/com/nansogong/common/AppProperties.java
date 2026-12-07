package com.nansogong.common;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.bind.ConstructorBinding;
import org.springframework.validation.annotation.Validated;

import jakarta.validation.Valid;
import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.NotNull;
import jakarta.validation.constraints.Pattern;
import jakarta.validation.constraints.Size;
import java.time.Duration;
import java.net.URI;
import java.util.List;

// ⚙️ application.yml 의 app.* 를 타입으로 읽는다
// 사용: 생성자에 AppProperties props 를 받고 props.external().kmaBaseUrl() 처럼 쓴다 (@Value 문자열 오타 방지)
// 값이 비어 있으면 서버가 뜰 때 바로 실패한다 (@Validated)
@Validated
@ConfigurationProperties(prefix = "app")
public record AppProperties(
        @Valid @NotNull Cors cors,
        @Valid @NotNull Jwt jwt,
        @Valid @NotNull Verification verification,
        @Valid @NotNull Crypto crypto,
        @Valid @NotNull External external,
        @Valid @NotNull Session session,
        @Valid @NotNull Sens sens,
        Internal internal,         // 일부러 @NotNull·@NotBlank 없음: 토큰이 비어도 서버는 뜨고, /internal/** 만 401 이 된다
        @Valid @NotNull Inventory inventory,
        @Valid @NotNull AiService aiService,
        @Valid @NotNull Forecast forecast,
        @Valid @NotNull TrendKeyword trendKeyword,
        @Valid @NotNull Coupon coupon,
        @Valid @NotNull Purchase purchase,
        @Valid @NotNull MallConnect mallConnect,
        Sales sales,
        Tossplace tossplace        // 일부러 @NotNull 없음: secret 이 비어도 서버는 뜨고, 웹훅만 503 이 된다
) {
    @ConstructorBinding
    public AppProperties {
        sales = sales == null ? new Sales(false) : sales;
    }

    /** 기존 설정을 직접 구성하는 호출은 주간 자동 실행을 켜지 않는다. */
    public AppProperties(Cors cors, Jwt jwt, Verification verification, Crypto crypto, External external,
                         Session session, Sens sens, Internal internal, Inventory inventory, AiService aiService,
                         Forecast forecast, TrendKeyword trendKeyword, Coupon coupon, Purchase purchase,
                         MallConnect mallConnect, Tossplace tossplace) {
        this(cors, jwt, verification, crypto, external, session, sens, internal, inventory, aiService,
                forecast, trendKeyword, coupon, purchase, mallConnect, new Sales(false), tossplace);
    }

    /** 주간 매출 분석 정기 작업. 로컬·테스트는 끄고 dev에서 켠다. */
    public record Sales(boolean weeklyAnalysisJobEnabled) {}

    public record Cors(@NotNull List<String> allowedOrigins) {}

    public record Jwt(@NotBlank String secret, @NotNull Duration accessTokenTtl, @NotNull Duration refreshTokenTtl) {}

    public record Verification(@NotNull Mode mode, String mockCode) {
        public enum Mode { MOCK, REAL }
    }

    public record Crypto(@NotBlank String credentialKey) {}

    public record Session(boolean cookieSecure, @NotBlank String cookieSameSite) {
        public Session {
            if (!java.util.Set.of("Strict", "Lax", "None").contains(cookieSameSite)
                    || ("None".equals(cookieSameSite) && !cookieSecure)) {
                throw new IllegalArgumentException("쿠키 SameSite·Secure 설정을 확인해 주세요");
            }
        }
    }
    // Python AI 워커 → Spring /internal/** 토큰 (환경변수 INTERNAL_API_TOKEN)
    public record Internal(String token) {
        @Override public String toString() { return "Internal[redacted]"; }
    }

    // 토스플레이스 웹훅 서명 secret (#353, 환경변수 TOSSPLACE_WEBHOOK_SECRET). 앱 키(x-access-key · x-secret-key)와 다른 값이다
    public record Tossplace(String webhookSecret) {
        @Override public String toString() { return "Tossplace[redacted]"; }
    }

    // Spring → Python AI 서비스 (#82). baseUrl · token 은 일부러 @NotBlank 없음: 비어도 서버는 뜨고 AI 작업 요청만 503
    // forecastReadTimeout: 수요예측(/forecast)은 바로 계산해서 돌려줘서 응답 제한 시간을 따로 둔다
    // trendReadTimeout: 트렌드 키워드(/trend-keywords)는 웹 검색까지 해서 몇 분 걸릴 수 있다 (#441)
    public record AiService(String baseUrl, String token, @NotNull Duration forecastReadTimeout, @NotNull Duration trendReadTimeout) {
        public boolean configured() {
            return baseUrl != null && !baseUrl.isBlank() && token != null && !token.isBlank();
        }
        @Override public String toString() { return "AiService[redacted]"; }
    }

    // 재고: deductJobEnabled = 판매 재고 차감 작업(InventoryDeductJob), stockAlertJobEnabled = 재고 부족 알림 작업(InventoryStockAlertJob),
    // policyJobEnabled = 재고 운영 기준 매일 산정 작업(InventoryPolicyJob), countReminderJobEnabled = 주간 재고 정비 알림 작업(InventoryCountReminderJob)
    // 등록 여부. 작업은 @ConditionalOnProperty 로 같은 키를 읽는다
    public record Inventory(boolean deductJobEnabled, boolean stockAlertJobEnabled, boolean policyJobEnabled, boolean countReminderJobEnabled) {}

    // 쿠폰 (#227): posSyncJobEnabled = 승인한 쿠폰의 POS 등록 · 결과 확인 작업(CouponPosSyncJob) 등록 여부. 작업은 @ConditionalOnProperty 로 같은 키를 읽는다
    public record Coupon(boolean posSyncJobEnabled) {}

    // 발주 (#408): sendJobEnabled = 승인한 발주를 연동 거래처에 보내고 결과를 확인하는 작업(PurchaseOrderSendJob) 등록 여부. 작업은 @ConditionalOnProperty 로 같은 키를 읽는다
    // partnerMalls (#463 · #457 결정 5) = 발주 제안이 대안을 찾는 제휴 쇼핑몰 (key · name). 비우면 제휴몰 대안 없음.
    //   key 는 거래처 supplier.mall_key 와 같은 값이다 (영어 소문자 · 숫자 · '-', 50자까지)
    public record Purchase(boolean sendJobEnabled, @Valid List<@NotNull @Valid PartnerMall> partnerMalls) {
        public Purchase {
            partnerMalls = partnerMalls == null ? List.of() : List.copyOf(partnerMalls);
        }

        // baseUrl = 사장님 브라우저가 여는 쇼핑몰 주소 (난소공과 연결하기 화면, #465). serverBaseUrl = Spring 이 연결 토큰을 받는 주소 (비면 baseUrl)
        public record PartnerMall(@NotBlank @Pattern(regexp = "[a-z0-9-]{1,50}") String key, @NotBlank @Size(max = 100) String name,
                                  String baseUrl, String serverBaseUrl) {
            public String serverUrl() {
                return serverBaseUrl == null || serverBaseUrl.isBlank() ? baseUrl : serverBaseUrl;
            }
        }

        public java.util.Optional<PartnerMall> partnerMall(String key) {
            return partnerMalls.stream().filter(m -> m.key().equals(key)).findFirst();
        }
    }

    // 쇼핑몰 연결 "난소공과 연결하기" (#465). clientSecret · redirectBaseUrl 은 일부러 @NotBlank 없음: 비어도 서버는 뜨고 연결 시작 · 콜백만 503
    public record MallConnect(@NotBlank String clientId, String clientSecret, String redirectBaseUrl, @NotNull Duration stateTtl) {
        public boolean configured() {
            return clientSecret != null && !clientSecret.isBlank() && redirectBaseUrl != null && !redirectBaseUrl.isBlank();
        }
        @Override public String toString() { return "MallConnect[redacted]"; }
    }

    // 수요 예측 (#126): 발주 · 재고 계산이 읽는 demand_forecast 의 model_version
    // autoJobEnabled = 매일 수요 예측 저장 작업(AgentForecastJob, #93)
    public record Forecast(@NotBlank String modelVersion, boolean autoJobEnabled) {}

    // 카페 트렌드 키워드 (#441): autoJobEnabled = 매일 정기 작업(AgentTrendKeywordJob). 로컬 false, 서버 true
    public record TrendKeyword(boolean autoJobEnabled) {}

    public record Sens(@NotBlank String baseUrl, String serviceId, String accessKey, String secretKey, String from) {
        @Override public String toString() { return "Sens[redacted]"; }
    }

    public record External(
            @NotBlank String dataGoKrServiceKey,
            @NotBlank String ntsBaseUrl,
            @NotBlank String kmaBaseUrl,
            @NotBlank String holidayBaseUrl,
            @NotBlank String naverDatalabBaseUrl,
            @NotBlank String naverClientId,
            @NotBlank String naverClientSecret,
            @NotBlank String posBaseUrl,
            @NotBlank String supplierBaseUrl,
            @NotBlank String mydataBaseUrl,
            @NotNull Duration connectTimeout,
            @NotNull Duration readTimeout,
            @NotBlank String kakaoBaseUrl,
            String kakaoRestApiKey,
            String kmaServiceKey,
            @NotBlank String tourBaseUrl,
            // 토스플레이스 Open API (#351). 키는 앱 하나의 키 쌍(x-access-key · x-secret-key)이라 모든 가맹점에 같은 값을 쓴다.
            // 키는 일부러 @NotBlank 없음: 비어도 서버는 뜨고, 토스를 부르는 기능만 503
            @NotBlank String tossplaceBaseUrl,
            String tossplaceAccessKey,
            String tossplaceAccessSecret,
            String shopBaseUrl                // 목업 쇼핑몰 (발주 제안 상품 확인, #305). 비어 있으면 쇼핑몰 조회를 하지 않는다
    ) {
        public boolean kakaoMock() { return isMock(kakaoBaseUrl, "/kakao"); }
        public boolean kmaMock() { return isMock(kmaBaseUrl, "/kma"); }
        public boolean tourMock() { return isMock(tourBaseUrl, "/tour"); }
        public boolean naverMock() { return isMock(naverDatalabBaseUrl, "/naver/v1/datalab"); }
        public boolean tossplaceMock() { return isMock(tossplaceBaseUrl, "/tossplace/api-public/openapi/v1"); }
        /**
         * 키 두 개가 다 있어야 토스를 부른다 (목업은 키 없이도 부른다).
         * 키는 https 이거나 이 PC 안(loopback, 테스트용 가짜 서버) 주소일 때만 실어 보낸다
         */
        public boolean tossplaceConfigured() {
            return tossplaceMock() || (keySafe(tossplaceBaseUrl)
                    && tossplaceAccessKey != null && !tossplaceAccessKey.isBlank()
                    && tossplaceAccessSecret != null && !tossplaceAccessSecret.isBlank());
        }

        private static boolean keySafe(String baseUrl) {
            URI uri = URI.create(baseUrl);
            return "https".equalsIgnoreCase(uri.getScheme())
                    || ("http".equalsIgnoreCase(uri.getScheme()) && List.of("localhost", "127.0.0.1", "::1", "[::1]").contains(uri.getHost()));
        }

        private static boolean isMock(String baseUrl, String path) {
            URI uri = URI.create(baseUrl);
            return uri.getHost() != null && List.of("localhost", "127.0.0.1", "mock", "::1", "[::1]").contains(uri.getHost())
                    && (path.equals(uri.getPath()) || (path + "/").equals(uri.getPath()));
        }

        @Override public String toString() { return "External[redacted]"; }
    }
}
