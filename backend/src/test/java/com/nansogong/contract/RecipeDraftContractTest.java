package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.RecipeContextResponse;
import com.nansogong.dto.RecipeDraftValidateRequest;
import com.nansogong.dto.RecipeDraftValidateResponse;
import com.nansogong.dto.RecipeDraftValidateResponse.Reason;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.RecipeAppliesTo;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 레시피 초안 내부 API 계약 (#35): contracts/recipe-draft/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python(pytest)도 같은 파일로 검증하므로, 칸 이름이 바뀌면 여기서 먼저 깨진다.
 * 실제 서버와 같은 JSON 설정을 쓰려고 Spring 이 만든 ObjectMapper 를 그대로 쓴다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class RecipeDraftContractTest {

    /** gradle 테스트는 backend 폴더에서 실행된다 → 저장소 맨 위의 contracts/ */
    private static final Path DIR = Path.of("..", "contracts", "recipe-draft");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;

    @Test
    void 검증_요청_예시를_읽을_수_있고_모르는_칸은_무시한다() throws Exception {
        RecipeDraftValidateRequest request = objectMapper.readValue(read("validate.request.json"), RecipeDraftValidateRequest.class);

        assertThat(request.menuName()).isEqualTo("딸기라떼");      // description 은 받지 않아도 오류 없이 무시
        assertThat(request.lines()).hasSize(3);
        assertThat(request.lines().get(0).itemId()).isEqualTo(2L);
        assertThat(request.lines().get(1).itemId()).isNull();
        // Python 은 Decimal 을 "30" 처럼 문자열로 보낸다 → BigDecimal 로 받아져야 한다
        assertThat(request.lines().get(1).quantity()).isEqualByComparingTo("30");
        assertThat(validator.validate(request)).isEmpty();         // 예시가 검증 규칙(@NotBlank 등)도 통과
    }

    @Test
    void 검증_응답은_통과_실패_예시와_같은_모양으로_나간다() throws Exception {
        for (String name : List.of("validate.valid.response.json", "validate.invalid.response.json")) {
            JsonNode example = objectMapper.readTree(read(name));
            // 예시를 Java 로 읽고(모르는 reason 코드면 실패) 다시 내보낸 모양이 예시와 같아야 한다
            RecipeDraftValidateResponse parsed = objectMapper.readValue(read(name), RecipeDraftValidateResponse.class);
            assertSameShape(name, example, objectMapper.valueToTree(parsed));
        }

        RecipeDraftValidateResponse valid = objectMapper.readValue(read("validate.valid.response.json"), RecipeDraftValidateResponse.class);
        assertThat(valid.valid()).isTrue();
        assertThat(valid.lines().get(2).reason()).isEqualTo(Reason.NEW_ITEM);   // 새 재료는 ok 이면서 NEW_ITEM
        assertThat(valid.lines().get(2).ok()).isTrue();
        assertThat(valid.missingCosts()).containsExactly(3L);                    // missingCosts 는 품목 번호 목록

        RecipeDraftValidateResponse invalid = objectMapper.readValue(read("validate.invalid.response.json"), RecipeDraftValidateResponse.class);
        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.lines().get(2).reason()).isEqualTo(Reason.ITEM_NOT_FOUND);
    }

    @Test
    void Java가_직접_만든_검증_응답도_예시와_같은_모양이다() throws Exception {
        RecipeDraftValidateResponse response = new RecipeDraftValidateResponse(true, List.of(
                new RecipeDraftValidateResponse.Line(true, null, 2L, new BigDecimal("200.000"), ItemUnit.ML, new BigDecimal("2.5")),
                new RecipeDraftValidateResponse.Line(true, Reason.NEW_ITEM, null, new BigDecimal("50.000"), ItemUnit.G, null)),
                List.of(), null, List.of(3L));
        assertSameShape("java", objectMapper.readTree(read("validate.valid.response.json")), objectMapper.valueToTree(response));
    }

    @Test
    void 맥락_응답이_예시와_같은_모양으로_나간다() throws Exception {
        RecipeContextResponse response = new RecipeContextResponse(
                List.of(new RecipeContextResponse.Item(3L, "딸기퓨레", ItemUnit.ML, null, null),
                        new RecipeContextResponse.Item(2L, "우유", ItemUnit.ML, new BigDecimal("2.5"), ItemCostSource.MANUAL)),
                List.of(new RecipeContextResponse.Menu(10L, "카페라떼", "커피", new BigDecimal("4500"), List.of(
                        new RecipeContextResponse.Line(1L, "원두", ItemUnit.G, new BigDecimal("18"), RecipeAppliesTo.ALL)))),
                null);   // 기본 메뉴 초안이면 baseMenu 는 null (옵션 초안 예시는 option.context.response.json, #220)

        JsonNode expected = objectMapper.readTree(read("context.response.json"));
        assertSameShape("context.response", expected, objectMapper.valueToTree(response));
    }

    // ---- 옵션 메뉴 초안 (#220): contracts/recipe-draft/option.*.json ----

    @Test
    void 옵션_검증_요청은_음수_수량을_그대로_받는다() throws Exception {
        RecipeDraftValidateRequest request = objectMapper.readValue(read("option.validate.request.json"), RecipeDraftValidateRequest.class);
        assertThat(request.lines().get(0).quantity()).isEqualByComparingTo("-200");   // 빼는 양 (Python 이 "-200" 문자열로 보낸다)
        assertThat(request.lines().get(1).itemId()).isNull();
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void 옵션_검증_응답은_예시와_같은_모양이고_OVER_DEDUCTED_를_읽는다() throws Exception {
        for (String name : List.of("option.validate.valid.response.json", "option.validate.invalid.response.json")) {
            RecipeDraftValidateResponse parsed = objectMapper.readValue(read(name), RecipeDraftValidateResponse.class);
            assertSameShape(name, objectMapper.readTree(read(name)), objectMapper.valueToTree(parsed));
        }
        RecipeDraftValidateResponse invalid = objectMapper.readValue(read("option.validate.invalid.response.json"), RecipeDraftValidateResponse.class);
        assertThat(invalid.lines()).extracting(RecipeDraftValidateResponse.Line::reason)
                .containsExactly(Reason.OVER_DEDUCTED, Reason.ITEM_NOT_FOUND, Reason.INVALID_QTY);
        assertThat(invalid.lines().get(0).normalizedQty()).isEqualByComparingTo("-250");
    }

    @Test
    void 옵션_맥락은_baseMenu_가_들어간_예시와_같은_모양으로_나간다() throws Exception {
        RecipeContextResponse.Line bean = new RecipeContextResponse.Line(1L, "원두", ItemUnit.G, new BigDecimal("18"), RecipeAppliesTo.ALL);
        RecipeContextResponse response = new RecipeContextResponse(
                List.of(new RecipeContextResponse.Item(2L, "우유", ItemUnit.ML, new BigDecimal("2.5"), ItemCostSource.MANUAL)),
                List.of(new RecipeContextResponse.Menu(10L, "카페라떼", "커피", new BigDecimal("4500"), List.of(bean))),
                new RecipeContextResponse.BaseMenu(10L, "카페라떼", List.of(bean)));
        assertSameShape("option.context.response", objectMapper.readTree(read("option.context.response.json")), objectMapper.valueToTree(response));
    }

    @Test
    void 옵션_작업_입력은_menuName_과_baseMenuName_이다() throws Exception {
        // RecipeDraftService.requestDraft 가 옵션 메뉴일 때 Python 에 보내는 input 과 같은 칸 (RecipeDraftRequestFlowTest 가 실제 값을 본다)
        assertThat(keys(objectMapper.readTree(read("option.job.input.json")))).containsExactlyInAnyOrder("menuName", "baseMenuName");
    }

    // ---- 도우미 ----

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /**
     * 칸 이름과 값의 종류(숫자 · 글자 · 참거짓 · 객체 · 배열)가 같은지 본다. 값 자체는 비교하지 않는다.
     * null 인 칸은 키가 있는지만 본다. 배열은 첫 원소끼리 비교한다.
     */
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
