package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.AgentSuggestionSaveRequest;
import com.nansogong.dto.PurchaseContextResponse;
import com.nansogong.dto.PurchaseLookupRequest;
import com.nansogong.dto.PurchaseLookupResponse;
import com.nansogong.dto.PurchasePlanRequest;
import com.nansogong.dto.PurchaseSuggestionPayload;
import com.nansogong.dto.PurchaseValidateResponse;
import com.nansogong.model.InventoryPurchaseConfig;
import com.nansogong.model.PurchaseAlternativeReason;
import com.nansogong.model.PurchaseDesignatedOutcome;
import com.nansogong.model.PurchaseLookupStatus;
import com.nansogong.model.PurchaseLookupType;
import com.nansogong.model.PurchaseOrderChannel;
import com.nansogong.model.PurchasePlanIssueCode;
import com.nansogong.model.SuggestionType;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 발주 제안 내부 API 계약 (#305 · #463 품목 단위): contracts/purchase-suggest/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python(ai/tests)도 같은 파일로 검증하므로, 칸 이름이 바뀌면 여기서 먼저 깨진다.
 * Spring 이 보내는 것(맥락 · 상품 확인 결과 · 검증 응답)은 다시 내보낸 모양까지, Python 이 보내는 것(계획 · 조회 요청 · 제안 저장)은 읽고 규칙을 통과하는지 본다.
 * 단골 가게 "대안 탐색"(alternatives.input.json · validate.manual.request.json)의 Spring 쪽은 #423 이다. 여기서는 계획 모양으로 읽히는지만 본다.
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class PurchaseSuggestContractTest {

    private static final Path DIR = Path.of("..", "contracts", "purchase-suggest");
    private static final Path EXECUTOR = Path.of("..", "contracts", "executor");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;

    @Test
    void 맥락_예시를_Java로_읽고_다시_내보내도_같은_모양이다() throws Exception {
        String json = Files.readString(DIR.resolve("context.response.json"));
        PurchaseContextResponse context = objectMapper.readValue(json, PurchaseContextResponse.class);

        assertThat(context.baseDate()).isEqualTo(LocalDate.of(2026, 12, 2));
        assertThat(context.supplier().orderChannel()).isEqualTo(PurchaseOrderChannel.BROWSER);
        assertThat(context.partnerMalls()).extracting(PurchaseContextResponse.PartnerMall::mallKey).containsExactly("mall-b");
        assertThat(context.partnerMalls().get(0).supplierId()).isNull();
        assertThat(context.item().itemId()).isEqualTo(21L);
        assertThat(context.item().purchaseConfig().substitutes().storageTypes())
                .containsExactly(InventoryPurchaseConfig.StorageType.ROOM);
        assertSameShape("context", objectMapper.readTree(json), objectMapper.valueToTree(context));
    }

    @Test
    void 상품_확인_요청_예시를_읽을_수_있다() throws Exception {
        PurchaseLookupRequest lookup = objectMapper.readValue(Files.readString(DIR.resolve("lookup.request.json")), PurchaseLookupRequest.class);
        assertThat(lookup.type()).isEqualTo(PurchaseLookupType.LOOKUP_PRODUCT);
        assertThat(lookup.supplierId()).isEqualTo(3L);
        assertThat(lookup.mallKey()).isNull();
        assertThat(lookup.payload().productId()).isEqualTo("P-1001");
        assertThat(validator.validate(lookup)).isEmpty();

        PurchaseLookupRequest search = objectMapper.readValue(Files.readString(DIR.resolve("search.request.json")), PurchaseLookupRequest.class);
        assertThat(search.type()).isEqualTo(PurchaseLookupType.SEARCH_PRODUCTS);
        assertThat(search.supplierId()).isNull();
        assertThat(search.mallKey()).isEqualTo("mall-b");
        assertThat(search.payload().keyword()).isEqualTo("브라질 산토스 원두 1kg");
        assertThat(validator.validate(search)).isEmpty();
    }

    @Test
    void 상품_확인_결과는_실행기_결과_모양이다() throws Exception {
        String json = Files.readString(EXECUTOR.resolve("result.lookup-product.succeeded.json"));
        JsonNode example = objectMapper.readTree(json);
        // 예시의 data 를 Java 상품 타입으로 읽어 Java 결과를 만든 뒤 모양을 비교한다
        PurchaseLookupResponse.Product product = objectMapper.treeToValue(example.get("data"), PurchaseLookupResponse.Product.class);
        PurchaseLookupResponse built = new PurchaseLookupResponse(example.get("commandId").asString(), 1L, PurchaseLookupType.LOOKUP_PRODUCT,
                PurchaseLookupStatus.SUCCEEDED, null, java.time.OffsetDateTime.parse(example.get("finishedAt").asString()), product);
        assertSameShape("lookup result", example, objectMapper.valueToTree(built));
    }

    @Test
    void 계획_예시를_읽을_수_있고_규칙도_통과한다() throws Exception {
        PurchasePlanRequest plan = objectMapper.readValue(Files.readString(DIR.resolve("validate.request.json")), PurchasePlanRequest.class);

        assertThat(plan.itemId()).isEqualTo(21L);
        assertThat(plan.designated().supplierId()).isEqualTo(3L);
        assertThat(plan.designated().outcome()).isEqualTo(PurchaseDesignatedOutcome.OUT_OF_STOCK);
        assertThat(plan.candidates()).hasSize(2);
        // Python 은 Decimal 을 "1000" 처럼 문자열로 보낸다 → BigDecimal 로 받아져야 한다
        assertThat(plan.candidates().get(0).unitsPerOrder()).isEqualByComparingTo("1000");
        assertThat(plan.candidates().get(0).mallKey()).isEqualTo("mall-b");
        assertThat(plan.candidates().get(0).alternative().reason()).isEqualTo(PurchaseAlternativeReason.OUT_OF_STOCK);
        assertThat(plan.candidates()).allMatch(PurchasePlanRequest.Candidate::hasOneShop);
        assertThat(validator.validate(plan)).isEmpty();
    }

    @Test
    void 단골_가게_대안_탐색_계획도_계획_모양으로_읽힌다() throws Exception {
        PurchasePlanRequest plan = objectMapper.readValue(Files.readString(DIR.resolve("validate.manual.request.json")), PurchasePlanRequest.class);

        assertThat(plan.designated().outcome()).isEqualTo(PurchaseDesignatedOutcome.MANUAL_SUPPLIER);
        assertThat(plan.designated().productRef()).isNull();
        assertThat(plan.candidates()).extracting(c -> c.alternative().reason()).containsOnly(PurchaseAlternativeReason.OWNER_REQUESTED);
        assertThat(validator.validate(plan)).isEmpty();
        JsonNode input = objectMapper.readTree(Files.readString(DIR.resolve("alternatives.input.json")));
        assertThat(keys(input)).containsExactlyInAnyOrder("suggestionId", "baseVersion");
    }

    @Test
    void 쇼핑몰_주_거래처_대안_추천_계획도_계획_모양으로_읽힌다() throws Exception {
        PurchasePlanRequest plan = objectMapper.readValue(Files.readString(DIR.resolve("validate.alternatives.request.json")), PurchasePlanRequest.class);

        assertThat(plan.designated().outcome()).isEqualTo(PurchaseDesignatedOutcome.OK);
        assertThat(plan.designated().productRef()).isEqualTo("P-1001");
        assertThat(plan.candidates()).allSatisfy(c -> {
            assertThat(c.alternative().reason()).isEqualTo(PurchaseAlternativeReason.OWNER_REQUESTED);
            assertThat(c.alternative().designatedProductRef()).isEqualTo("P-1001");
            assertThat(c.hasOneShop()).isTrue();
        });
        assertThat(validator.validate(plan)).isEmpty();
    }

    @Test
    void 검증_응답_예시를_Java로_읽고_다시_내보내도_같은_모양이다() throws Exception {
        for (String name : List.of("validate.valid.response.json", "validate.partial.response.json")) {
            String json = Files.readString(DIR.resolve(name));
            PurchaseValidateResponse parsed = objectMapper.readValue(json, PurchaseValidateResponse.class);   // 모르는 코드면 실패
            assertSameShape(name, objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        }
        PurchaseValidateResponse partial = objectMapper.readValue(Files.readString(DIR.resolve("validate.partial.response.json")),
                PurchaseValidateResponse.class);
        assertThat(partial.valid()).isTrue();
        assertThat(partial.candidates().get(0).valid()).isFalse();
        assertThat(partial.candidates().get(0).issues()).extracting(PurchaseValidateResponse.Issue::code)
                .containsExactly(PurchasePlanIssueCode.ARRIVAL_TOO_LATE);
        assertThat(partial.candidates().get(1).valid()).isTrue();
    }

    @Test
    void 제안_저장_예시의_payload_는_발주_제안_payload_로_읽히고_규칙을_통과한다() throws Exception {
        AgentSuggestionSaveRequest request = objectMapper.readValue(Files.readString(DIR.resolve("suggestion.request.json")),
                AgentSuggestionSaveRequest.class);
        assertThat(request.suggestionType()).isEqualTo(SuggestionType.PURCHASE);
        assertThat(request.workflowKey()).isEqualTo("purchase:store:1:item:21:0");   // PurchaseSuggestService 업무 키 모양
        assertThat(validator.validate(request)).isEmpty();

        PurchaseSuggestionPayload payload = objectMapper.convertValue(request.payload(), PurchaseSuggestionPayload.class);
        assertThat(payload.itemId()).isEqualTo(21L);
        assertThat(payload.candidates()).hasSize(2);
        assertThat(payload.candidates().get(0).totalAmount()).isEqualByComparingTo("241000");
        assertThat(payload.candidates().get(0).lineAmount()).isEqualByComparingTo("238000");
        assertThat(payload.candidates().get(0).candidateId()).isNull();   // 후보 번호는 Spring 이 저장할 때 붙인다
        assertThat(payload.toPlan().candidates().get(1).supplierId()).isEqualTo(3L);
        assertThat(validator.validate(payload)).isEmpty();
    }

    /** 칸 이름과 값의 종류가 같은지 본다. 값 자체 · null 칸 내용은 비교하지 않는다. 배열은 첫 원소끼리 (쿠폰 계약 테스트와 같은 규칙) */
    private void assertSameShape(String where, JsonNode expected, JsonNode actual) {
        if (expected.isObject()) {
            assertThat(actual.isObject()).as(where + " 는 객체").isTrue();
            assertThat(keys(actual)).as(where + " 의 칸 이름").isEqualTo(keys(expected));
            for (String key : keys(expected)) {
                JsonNode e = expected.get(key);
                JsonNode a = actual.get(key);
                if (!e.isNull() && !a.isNull()) {
                    assertSameShape(where + "." + key, e, a);
                }
            }
        } else if (expected.isArray()) {
            assertThat(actual.isArray()).as(where + " 는 배열").isTrue();
            if (!expected.isEmpty() && !actual.isEmpty()) {
                assertSameShape(where + "[0]", expected.get(0), actual.get(0));
            }
        } else {
            assertThat(actual.getNodeType()).as(where + " 의 값 종류").isEqualTo(expected.getNodeType());
        }
    }

    private Set<String> keys(JsonNode node) {
        return node.properties().stream().map(Map.Entry::getKey).collect(Collectors.toSet());
    }
}
