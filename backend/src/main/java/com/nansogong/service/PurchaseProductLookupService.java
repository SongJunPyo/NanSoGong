package com.nansogong.service;

import com.fasterxml.jackson.annotation.JsonIgnoreProperties;
import com.nansogong.common.AppProperties;
import com.nansogong.dto.PurchaseLookupRequest;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.model.PurchaseLookupStatus;
import com.nansogong.model.PurchaseLookupType;
import com.nansogong.model.PurchaseOrderChannel;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;
import org.springframework.web.client.RestClientResponseException;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * 발주 제안 상품 확인 (#305). Python 이 요청하면 Spring 이 주문 방식대로 조회하고 **실행기 결과 모양**으로 돌려준다 (contracts/executor).
 * - BROWSER(쇼핑몰): Spring 이 상품 조회 API 를 직접 부른다 (실행기 화면 읽기 대신, #580).
 *   목업 주소(app.external.shop-base-url)가 있으면 목업 하나가 모든 쇼핑몰 조회를 받는다 (로컬 · dev).
 *   비어 있으면 쇼핑몰마다 그 쇼핑몰(설정 app.purchase.partner-malls)의 {serverUrl}/shop/v1 을 부른다 (데모 쇼핑몰 조회 API, prod).
 *   쇼핑몰 키가 없는 쇼핑몰 거래처는 조회할 곳이 없어 LOOKUP_ERROR 다
 * - API(연동 거래처): 거래처 서버 상품 목록(/products)에서 찾아 바꾼다. 옵션이 없는 상품이라 options 는 빈 목록,
 *   도착 예정일 = 오늘(한국) + 상품 배송 기간 (품절이면 null), 판매자 = 응답의 거래처 이름
 *   🚨 한계: 거래처 서버 주소가 하나라 매장의 API 거래처는 모두 같은 목록을 본다 (거래처 ↔ 서버 연결 integration_id 미사용).
 *   API 거래처가 둘 이상이면 다른 거래처 상품이 섞일 수 있다. 발주 실행(P5)에서 주문 보내기와 함께 연동으로 잇는다
 * 응답 상태 → 결과: 200 성공 · 404 PRODUCT_NOT_FOUND · 401 NEEDS_AUTH · 그 밖 · 시간 초과 · 모양 오류 · 요청과 다른 productId 는 LOOKUP_ERROR (품절이 아니다).
 * 상품 하나 조회 결과는 Redis 에 작업 · 쇼핑몰별로 남겨 검증이 후보 · 대안 사유와 대조한다 (검색 결과는 남기지 않는다: 계획은 상품 조회 값만 쓴다).
 * 제휴 쇼핑몰(#463)도 쇼핑몰(BROWSER)이라 같은 규칙이다. 🚨 한계: 목업을 쓰면 모든 쇼핑몰이 같은 목업 상품을 본다.
 * 조회 기록은 쇼핑몰 키로 나눠서 쇼핑몰끼리 섞이지 않는다.
 */
@Slf4j
@Service
public class PurchaseProductLookupService {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    /** 작업 기한(발주 제안 15분)보다 넉넉히. 지나면 그 작업의 조회 기록이 없어 검증이 "조회한 적 없음"이 된다 */
    static final Duration CHECK_TTL = Duration.ofHours(1);
    private static final Set<String> AUTH_CODES = Set.of("AUTH_REQUIRED", "SESSION_EXPIRED");

    private final RestClient shop;
    private final RestClient supplier;
    private final boolean shopConfigured;
    private final AppProperties.Purchase purchase;
    private final StringRedisTemplate redis;
    private final JsonMapper jsonMapper;

    public PurchaseProductLookupService(@Qualifier("shopRestClient") RestClient shop,
                                        @Qualifier("supplierRestClient") RestClient supplier,
                                        AppProperties props, StringRedisTemplate redis, JsonMapper jsonMapper) {
        this.shop = shop;
        this.supplier = supplier;
        String shopUrl = props.external().shopBaseUrl();
        this.shopConfigured = shopUrl != null && !shopUrl.isBlank();
        this.purchase = props.purchase();
        this.redis = redis;
        this.jsonMapper = jsonMapper;
    }

    /** 조회 기록 · 대조에 쓰는 쇼핑몰 키: 등록한 거래처면 supplier:{번호}, 거래처로 등록하지 않은 제휴몰이면 mall:{키} */
    public static String shopKey(Long supplierId, String mallKey) {
        return supplierId != null ? "supplier:" + supplierId : "mall:" + mallKey;
    }

    /**
     * 상품 하나 조회 · 검색. 조회 실패도 200 결과(FAILED · NEEDS_AUTH)로 준다. 요청 모양이 틀리면 400.
     *
     * @param shopKey 조회할 쇼핑몰 ({@link #shopKey}). 조회 기록을 이 키로 나눠 남긴다
     * @param mallKey 그 쇼핑몰의 키 (설정 app.purchase.partner-malls 의 key). 쇼핑몰이 아니거나 키가 없으면 null
     * @param channel 그 쇼핑몰의 주문 방식 (BROWSER = 쇼핑몰 상품 조회 API, API = 거래처 서버)
     */
    public PurchaseLookupResponse lookup(Long jobId, Long storeId, String shopKey, String mallKey, PurchaseOrderChannel channel,
                                         PurchaseLookupRequest request) {
        String commandId = UUID.randomUUID().toString();
        if (request.type() == PurchaseLookupType.LOOKUP_PRODUCT) {
            String productId = required(request.payload().productId(), "productId");
            Outcome outcome = channel == PurchaseOrderChannel.BROWSER ? shopProduct(mallKey, productId) : supplierProduct(productId);
            PurchaseProductCheck check = new PurchaseProductCheck(outcome.status(), outcome.errorCode(), now(), (PurchaseLookupResponse.Product) outcome.data());
            save(jobId, shopKey, productId, check);
            return new PurchaseLookupResponse(commandId, storeId, request.type(), check.status(), check.errorCode(), check.finishedAt(), check.product());
        }
        String keyword = required(request.payload().keyword(), "keyword");
        Outcome outcome = channel == PurchaseOrderChannel.BROWSER ? shopSearch(mallKey, keyword) : supplierSearch(keyword);
        return new PurchaseLookupResponse(commandId, storeId, request.type(), outcome.status(), outcome.errorCode(), now(), outcome.data());
    }

    /** 이 작업에서 그 쇼핑몰의 그 상품을 마지막으로 조회한 결과. 없으면 null */
    public PurchaseProductCheck lastCheck(Long jobId, String shopKey, String productId) {
        String value = redis.opsForValue().get(key(jobId, shopKey, productId));
        return value == null ? null : jsonMapper.readValue(value, PurchaseProductCheck.class);
    }

    // ---- 쇼핑몰 (BROWSER) ----

    /**
     * 쇼핑몰 상품 조회 API 주소. 목업 주소가 있으면 "" (shopRestClient 의 기본 주소 = 목업),
     * 없으면 그 쇼핑몰의 {serverUrl}/shop/v1 (shopRestClient 에 기본 주소가 없어 전체 주소로 부른다).
     * 쇼핑몰 키가 없거나 설정에 없는 쇼핑몰 · 주소가 빈 쇼핑몰이면 null
     */
    String shopBase(String mallKey) {
        if (shopConfigured) {
            return "";
        }
        if (mallKey == null) {
            return null;
        }
        return purchase.partnerMall(mallKey).map(AppProperties.Purchase.PartnerMall::serverUrl)
                .filter(url -> url != null && !url.isBlank())
                .map(url -> url.strip().replaceAll("/+$", "") + "/shop/v1")
                .orElse(null);
    }

    private Outcome shopProduct(String mallKey, String productId) {
        String base = shopBase(mallKey);
        if (base == null) {
            return failed("LOOKUP_ERROR");
        }
        try {
            PurchaseLookupResponse.Product product = read(shop.get().uri(base + "/products/{productId}", productId)
                    .retrieve().body(String.class), PurchaseLookupResponse.Product.class);
            if (!wellFormed(product)) {
                return failed("LOOKUP_ERROR");
            }
            if (!productId.equals(product.productId())) {   // 다른 상품 결과를 이 상품 조회로 남기지 않는다
                log.warn("쇼핑몰이 요청과 다른 상품을 돌려줌");
                return failed("LOOKUP_ERROR");
            }
            return succeeded(withoutArrivalIfOutOfStock(product));
        } catch (RestClientResponseException e) {
            return fromError(e, true);
        } catch (RestClientException e) {
            log.warn("쇼핑몰 상품 조회 실패: {}", e.getClass().getSimpleName());
            return failed("LOOKUP_ERROR");
        }
    }

    private Outcome shopSearch(String mallKey, String keyword) {
        String base = shopBase(mallKey);
        if (base == null) {
            return failed("LOOKUP_ERROR");
        }
        try {
            PurchaseLookupResponse.Search search = read(shop.get().uri(base + "/products?keyword={keyword}", keyword)
                    .retrieve().body(String.class), PurchaseLookupResponse.Search.class);
            if (search == null || search.products() == null || search.products().stream().anyMatch(p -> p == null || p.productId() == null)) {
                return failed("LOOKUP_ERROR");
            }
            return succeeded(new PurchaseLookupResponse.Search(keyword, search.products()));
        } catch (RestClientResponseException e) {
            return fromError(e, false);
        } catch (RestClientException e) {
            log.warn("쇼핑몰 검색 실패: {}", e.getClass().getSimpleName());
            return failed("LOOKUP_ERROR");
        }
    }

    // ---- 연동 거래처 (API) ----

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SupplierCatalog(String supplierName, List<SupplierProduct> products) {}

    @JsonIgnoreProperties(ignoreUnknown = true)
    record SupplierProduct(String sku, String name, String unit, Long packSize, Long unitPrice, Integer leadTimeDays,
                           Long shippingFee, Boolean inStock) {}

    private Outcome supplierProduct(String productId) {
        Catalog result = catalog();
        if (result.error() != null) {
            return result.error();
        }
        return result.catalog().products().stream().filter(p -> productId.equals(p.sku())).findFirst()
                .map(p -> toProduct(result.catalog().supplierName(), p))
                .map(product -> wellFormed(product) ? succeeded(product) : failed("LOOKUP_ERROR"))
                .orElseGet(() -> failed("PRODUCT_NOT_FOUND"));
    }

    private Outcome supplierSearch(String keyword) {
        Catalog result = catalog();
        if (result.error() != null) {
            return result.error();
        }
        String needle = squash(keyword);
        String seller = result.catalog().supplierName();
        return succeeded(new PurchaseLookupResponse.Search(keyword, result.catalog().products().stream()
                .filter(p -> squash(p.name()).contains(needle))
                .map(p -> new PurchaseLookupResponse.Summary(p.sku(), p.name(), seller, p.unitPrice(), p.shippingFee(), p.inStock()))
                .toList()));
    }

    /** 거래처 서버의 지금 상품 (상품 코드 → 상품, 판매자 = 거래처 이름). 실행기 결과 모양으로 바꾼 것 */
    public record SupplierProducts(String sellerName, Map<String, PurchaseLookupResponse.Product> bySku) {}

    /**
     * 거래처 서버의 지금 상품 목록 (#408 보내기 직전 대조). 조회 기록(Redis)을 남기지 않는다. 조회 실패면 null.
     * 도착 예정일 = 오늘(KST) + 상품 배송 기간 (재고 있을 때만, 상품 확인과 같은 규칙)
     */
    public SupplierProducts supplierProductsNow() {
        Catalog result = catalog();
        if (result.error() != null) {
            return null;
        }
        String seller = result.catalog().supplierName();
        Map<String, PurchaseLookupResponse.Product> bySku = new LinkedHashMap<>();
        result.catalog().products().stream().filter(p -> p.sku() != null)
                .forEach(p -> bySku.putIfAbsent(p.sku(), toProduct(seller, p)));
        return new SupplierProducts(seller, bySku);
    }

    /** 거래처 서버 상품 목록 또는 실패 결과 (둘 중 하나) */
    private record Catalog(SupplierCatalog catalog, Outcome error) {}

    private Catalog catalog() {
        try {
            SupplierCatalog c = read(supplier.get().uri("/products").retrieve().body(String.class), SupplierCatalog.class);
            if (c == null || c.products() == null || c.products().stream().anyMatch(Objects::isNull)) {
                return new Catalog(null, failed("LOOKUP_ERROR"));
            }
            return new Catalog(c, null);
        } catch (RestClientResponseException e) {
            return new Catalog(null, fromError(e, false));
        } catch (RestClientException e) {
            log.warn("거래처 상품 목록 조회 실패: {}", e.getClass().getSimpleName());
            return new Catalog(null, failed("LOOKUP_ERROR"));
        }
    }

    /** 실행기 계약: 품절이면 도착 예정일은 null (Python 모델이 재고 있음 ⇔ 도착 예정일 있음을 확인한다) */
    private static PurchaseLookupResponse.Product withoutArrivalIfOutOfStock(PurchaseLookupResponse.Product p) {
        return p.inStock() || p.expectedDeliveryDate() == null ? p
                : new PurchaseLookupResponse.Product(p.productId(), p.name(), p.sellerName(), p.options(), p.packQty(), p.packUnit(),
                        p.price(), p.shippingFee(), null, p.inStock());
    }

    private static PurchaseLookupResponse.Product toProduct(String sellerName, SupplierProduct p) {
        boolean inStock = Boolean.TRUE.equals(p.inStock());
        LocalDate arrival = inStock && p.leadTimeDays() != null ? LocalDate.now(KST).plusDays(p.leadTimeDays()) : null;
        return new PurchaseLookupResponse.Product(p.sku(), p.name(), sellerName, List.of(), p.packSize(), p.unit(),
                p.unitPrice(), p.shippingFee(), arrival, p.inStock());
    }

    // ---- 공통 ----

    private record Outcome(PurchaseLookupStatus status, String errorCode, Object data) {}

    private static Outcome succeeded(Object data) {
        return new Outcome(PurchaseLookupStatus.SUCCEEDED, null, data);
    }

    private static Outcome failed(String code) {
        return new Outcome(PurchaseLookupStatus.FAILED, code, null);
    }

    /** 401 → 로그인 필요, 404(상품 하나) → 상품 없음, 그 밖 → 조회 오류 */
    private Outcome fromError(RestClientResponseException e, boolean productLookup) {
        int status = e.getStatusCode().value();
        if (status == HttpStatus.UNAUTHORIZED.value()) {
            String code = errorCode(e);
            return new Outcome(PurchaseLookupStatus.NEEDS_AUTH, AUTH_CODES.contains(code) ? code : "AUTH_REQUIRED", null);
        }
        if (productLookup && status == HttpStatus.NOT_FOUND.value()) {
            return failed("PRODUCT_NOT_FOUND");
        }
        log.warn("상품 확인 응답 오류: {}", status);
        return failed("LOOKUP_ERROR");
    }

    private String errorCode(RestClientResponseException e) {
        try {
            JsonNode body = jsonMapper.readTree(e.getResponseBodyAsString());
            return body.path("code").asString("");
        } catch (RuntimeException ignored) {
            return "";
        }
    }

    /** 실행기 계약의 필수 칸이 다 있는지. 재고가 있으면 도착 예정일이 있어야 한다 */
    private static boolean wellFormed(PurchaseLookupResponse.Product p) {
        return p != null && p.productId() != null && p.name() != null && p.sellerName() != null && p.packQty() != null
                && p.packUnit() != null && p.price() != null && p.shippingFee() != null && p.inStock() != null
                && (!p.inStock() || p.expectedDeliveryDate() != null)
                && (p.options() == null || p.options().stream().allMatch(o -> o != null && o.optionId() != null));
    }

    /**
     * 응답 본문을 글자로 받아 직접 읽는다. 목업 거래처는 Content-Type 을 주지 않아 RestClient 가 JSON 으로 읽지 못한다.
     * 본문이 비었거나 JSON 이 아니면 null (부르는 쪽이 LOOKUP_ERROR 로)
     */
    private <T> T read(String body, Class<T> type) {
        if (body == null || body.isBlank()) {
            return null;
        }
        try {
            return jsonMapper.readValue(body, type);
        } catch (RuntimeException e) {
            log.warn("상품 확인 응답을 읽지 못함: {}", e.getClass().getSimpleName());
            return null;
        }
    }

    private void save(Long jobId, String shopKey, String productId, PurchaseProductCheck check) {
        redis.opsForValue().set(key(jobId, shopKey, productId), jsonMapper.writeValueAsString(check), CHECK_TTL);
    }

    /** purchase:lookup:{작업}:{쇼핑몰 키}:{상품 코드}. 상품 코드가 맨 끝이라 코드에 ':' 가 있어도 다른 쇼핑몰 키와 섞이지 않는다 */
    private static String key(Long jobId, String shopKey, String productId) {
        return "purchase:lookup:" + jobId + ":" + shopKey + ":" + productId;
    }

    private static OffsetDateTime now() {
        return OffsetDateTime.now(KST).truncatedTo(ChronoUnit.SECONDS);
    }

    private static String required(String value, String field) {
        if (value == null || value.isBlank()) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "payload." + field + " 가 필요합니다");
        }
        return value.strip();
    }

    private static String squash(String s) {
        return s == null ? "" : s.replaceAll("\\s+", "").toLowerCase(Locale.ROOT);
    }
}
