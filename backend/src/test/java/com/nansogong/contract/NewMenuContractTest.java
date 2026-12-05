package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.AgentSuggestionSaveRequest;
import com.nansogong.dto.MenuSearchTrendResponse;
import com.nansogong.dto.MenuSuggestContextResponse;
import com.nansogong.dto.MenuSuggestStartRequest;
import com.nansogong.dto.MenuSuggestTrendRequest;
import com.nansogong.dto.MenuSuggestTrendResponse;
import com.nansogong.dto.RecipeContextResponse;
import com.nansogong.dto.RecipeDraftValidateRequest;
import com.nansogong.dto.RecipeDraftValidateResponse;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSuggestDirection;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.SuggestionType;
import jakarta.validation.Validator;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.ObjectMapper;

import java.lang.reflect.RecordComponent;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.Instant;
import java.time.LocalDate;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 신메뉴 추천 내부 API 계약 (#133 · #132): contracts/new-menu/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python 계약 테스트도 같은 파일을 읽는다. 칸 이름이 바뀌면 여기서 먼저 깨진다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class NewMenuContractTest {

    private static final Path DIR = Path.of("..", "contracts", "new-menu");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;

    @Test
    void 맥락_응답은_예시와_같은_모양이다() throws Exception {
        String json = read("context.response.json");
        MenuSuggestContextResponse parsed = objectMapper.readValue(json, MenuSuggestContextResponse.class);
        assertSameShape("context", objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        assertThat(parsed.menus().get(1).saleStatus()).isEqualTo(MenuSaleStatus.INACTIVE);   // 판매 중지 메뉴도 들어 있다
        assertThat(parsed.categories()).extracting(MenuSuggestContextResponse.Category::group).contains(MenuGroup.DRINK, MenuGroup.FOOD);
        assertThat(parsed.items().get(0).unitCost()).isNull();                               // 모르는 단가는 null (0 아님)
        assertThat(parsed.items().get(0).stock()).isNull();                                  // 기준점 없는 재고는 null (0 아님)
        assertThat(parsed.items().get(2).stock()).isEqualByComparingTo("1200.5");
        // 우유 · 원두 재고를 아므로 STOCK_NOT_PROVIDED 는 오지 않는다. 단가는 하나라도 없으면 온다 (#234)
        assertThat(parsed.dataGaps()).contains("MISSING_UNIT_COST").doesNotContain("STOCK_NOT_PROVIDED");

        // Java 가 직접 만든 응답도 같은 모양 (null 칸도 키가 있다)
        MenuSuggestContextResponse made = new MenuSuggestContextResponse(
                List.of(new MenuSuggestContextResponse.Item(1L, "원두", ItemUnit.G, new BigDecimal("25"), ItemCostSource.MANUAL, null)),
                List.of(new MenuSuggestContextResponse.Menu(10L, "카페라떼", "커피", new BigDecimal("4500"), MenuSaleStatus.ON_SALE, false,
                        List.of(new RecipeContextResponse.Line(1L, "원두", ItemUnit.G, new BigDecimal("18"), RecipeAppliesTo.ALL)))),
                List.of(new MenuSuggestContextResponse.Category("커피", MenuGroup.DRINK)),
                new MenuSuggestContextResponse.Sales(LocalDate.of(2026, 11, 2), LocalDate.of(2026, 11, 29), LocalDate.of(2026, 10, 5),
                        LocalDate.of(2026, 11, 1), true, true,
                        List.of(new MenuSuggestContextResponse.SalesMenu(10L, "카페라떼", "커피", 320L, new BigDecimal("12.5"))), List.of()),
                List.of("MISSING_UNIT_COST"));
        assertSameShape("java", objectMapper.readTree(json), objectMapper.valueToTree(made));
    }

    @Test
    void 트렌드_요청_응답은_예시와_같은_모양이다() throws Exception {
        MenuSuggestTrendRequest request = objectMapper.readValue(read("trends.request.json"), MenuSuggestTrendRequest.class);
        assertThat(request.keywords()).containsExactly("뱅쇼", "유자차");
        assertThat(validator.validate(request)).isEmpty();

        for (String name : List.of("trends.response.json", "trends.unavailable.response.json")) {
            MenuSuggestTrendResponse parsed = objectMapper.readValue(read(name), MenuSuggestTrendResponse.class);
            assertSameShape(name, objectMapper.readTree(read(name)), objectMapper.valueToTree(parsed));
        }
        assertSameShape("unavailable", objectMapper.readTree(read("trends.unavailable.response.json")),
                objectMapper.valueToTree(MenuSuggestTrendResponse.unavailable("NOT_CONFIGURED")));
        MenuSuggestTrendResponse made = new MenuSuggestTrendResponse(true, null, "NAVER_DATALAB", false, Instant.parse("2026-11-30T03:00:00Z"),
                LocalDate.of(2026, 9, 7), LocalDate.of(2026, 11, 29), "week",
                List.of(new MenuSuggestTrendResponse.Keyword("뱅쇼", List.of(new MenuSearchTrendResponse.Point(LocalDate.of(2026, 9, 7), new BigDecimal("12.5"))))));
        assertSameShape("java", objectMapper.readTree(read("trends.response.json")), objectMapper.valueToTree(made));
    }

    @Test
    void 제안_저장_예시는_검증을_통과하고_payload_lines_는_초안_검증_요청으로_읽힌다() throws Exception {
        AgentSuggestionSaveRequest request = objectMapper.readValue(read("suggestion.request.json"), AgentSuggestionSaveRequest.class);
        assertThat(validator.validate(request)).isEmpty();
        assertThat(request.suggestionType()).isEqualTo(SuggestionType.MENU);
        assertThat(request.workflowKey()).startsWith("new-menu:store:");

        // 서버가 저장 전 확인 · 상세에서 payload 를 레시피 초안 검증 요청으로 읽는다 (category · reason · keywords 는 무시)
        RecipeDraftValidateRequest draft = objectMapper.convertValue(request.payload(), RecipeDraftValidateRequest.class);
        assertThat(draft.menuName()).isEqualTo("딸기 크림 라떼");
        assertThat(draft.lines()).hasSize(3);
        assertThat(draft.lines().get(0).quantity()).isEqualByComparingTo("200");   // Python 은 Decimal 을 문자열로 보낸다

        // evidence 의 검증 결과 칸은 recipe-drafts/validate 응답과 같은 모양 (#78 비교)
        @SuppressWarnings("unchecked")
        Map<String, Object> evidence = request.evidence();
        RecipeDraftValidateResponse check = objectMapper.convertValue(evidence, RecipeDraftValidateResponse.class);
        assertThat(check.lines().get(2).reason()).isEqualTo(RecipeDraftValidateResponse.Reason.NEW_ITEM);
        assertThat(evidence).containsKeys("usedItems", "newItems", "sales", "stock", "trends", "dataGaps", "baseDate", "focus");
    }

    @Test
    void 작업_입력은_시작_요청과_같은_칸이다() throws Exception {
        JsonNode input = objectMapper.readTree(read("job.input.json"));
        assertThat(keys(input)).containsExactlyInAnyOrderElementsOf(
                Arrays.stream(MenuSuggestStartRequest.class.getRecordComponents()).map(RecordComponent::getName).toList());
        MenuSuggestStartRequest parsed = objectMapper.treeToValue(input, MenuSuggestStartRequest.class);   // enum 값 · 번호 목록이 읽힌다
        assertThat(parsed.direction()).isEqualTo(MenuSuggestDirection.STOCK);
        assertThat(parsed.itemIds()).hasSizeBetween(1, 3);
        assertThat(parsed.focus().length()).isLessThanOrEqualTo(100);
    }

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /** 칸 이름과 값의 종류가 같은지 본다 (RecipeDraftContractTest 와 같은 규칙). null 인 칸은 키만, 배열은 첫 원소끼리 */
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
