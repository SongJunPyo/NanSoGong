package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.AgentSuggestionSaveRequest;
import com.nansogong.dto.MenuImproveContextResponse;
import com.nansogong.dto.MenuImproveTargetResponse;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.MenuCostGroup;
import com.nansogong.model.SuggestionType;
import com.nansogong.service.MenuImproveCheckService;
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
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 메뉴 개선 추천 내부 API 계약 (#185): contracts/menu-improve/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python 계약 테스트도 같은 파일을 읽는다. 칸 이름이 바뀌면 여기서 먼저 깨진다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class MenuImproveContractTest {

    private static final Path DIR = Path.of("..", "contracts", "menu-improve");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;
    @Autowired MenuImproveCheckService checkService;

    @Test
    void 맥락_응답은_예시와_같은_모양이다() throws Exception {
        String json = read("context.response.json");
        MenuImproveContextResponse parsed = objectMapper.readValue(json, MenuImproveContextResponse.class);
        assertSameShape("context", objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        assertThat(parsed.target().costGroup()).isEqualTo(MenuCostGroup.MILK_DRINK);
        assertThat(parsed.target().reasons()).containsExactly(MenuImproveTargetResponse.Reason.COST_RATE_OVER_TARGET, MenuImproveTargetResponse.Reason.PROFIT_DROPPED);
        // 예시 숫자도 서버 계산 규칙과 맞는다: 원가 = 18 × 25 + 200 × 4 + 1 × 120, 원가율 = 1,370 ÷ 4,000
        assertThat(parsed.target().cost()).isEqualByComparingTo("1370");
        assertThat(parsed.target().costRate()).isEqualByComparingTo("34.3");
        assertThat(parsed.target().profitChangeRate()).isEqualByComparingTo("-10.8");   // (2,630 − 2,950) ÷ 2,950

        // Java 가 직접 만든 응답도 같은 모양 (null 칸도 키가 있다)
        MenuImproveTargetResponse target = new MenuImproveTargetResponse(10L, "카페라떼", "커피", MenuCostGroup.MILK_DRINK, new BigDecimal("4000"),
                new BigDecimal("1370.00"), new BigDecimal("34.3"), new BigDecimal("30.00"), false, new BigDecimal("2630.00"),
                null, null, null, null, List.of(MenuImproveTargetResponse.Reason.COST_RATE_OVER_TARGET));
        MenuImproveContextResponse made = new MenuImproveContextResponse(LocalDate.of(2026, 12, 1), LocalDate.of(2026, 11, 3), target,
                List.of(new MenuImproveContextResponse.Line(2L, "우유", ItemUnit.ML, new BigDecimal("200"), new BigDecimal("4"), null)),
                List.of("카페라떼"));
        assertSameShape("java", objectMapper.readTree(json), objectMapper.valueToTree(made));
    }

    @Test
    void 제안_저장_예시는_검증을_통과하고_payload_는_서버가_읽는_모양이다() throws Exception {
        AgentSuggestionSaveRequest request = objectMapper.readValue(read("suggestion.request.json"), AgentSuggestionSaveRequest.class);
        assertThat(validator.validate(request)).isEmpty();
        assertThat(request.suggestionType()).isEqualTo(SuggestionType.MENU);
        assertThat(request.workflowKey()).isEqualTo(MenuImproveCheckService.workflowKey(10L));

        MenuImproveCheckService.Payload payload = checkService.payloadOf(request.payload());
        assertThat(payload.menuId()).isEqualTo(10L);
        assertThat(payload.direction()).isNotBlank();
        assertThat(payload.suggestedName()).isEqualTo("고소한 우유 라떼");
        assertThat(keys(objectMapper.valueToTree(request.payload()))).isEqualTo(Set.of("menuId", "direction", "suggestedName"));

        // evidence 는 맥락의 baseDate · comparedDate · target · lines 를 그대로 옮긴다
        JsonNode evidence = objectMapper.valueToTree(request.evidence());
        JsonNode context = objectMapper.readTree(read("context.response.json"));
        assertThat(keys(evidence)).isEqualTo(Set.of("baseDate", "comparedDate", "target", "lines"));
        assertSameShape("evidence.target", context.get("target"), evidence.get("target"));
        assertSameShape("evidence.lines", context.get("lines"), evidence.get("lines"));
    }

    @Test
    void 작업_입력은_menuId_하나다() throws Exception {
        JsonNode input = objectMapper.readTree(read("job.input.json"));
        assertThat(keys(input)).containsExactly("menuId");
        assertThat(input.get("menuId").isIntegralNumber()).isTrue();
    }

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /** 칸 이름과 값의 종류가 같은지 본다 (NewMenuContractTest 와 같은 규칙). null 인 칸은 키만, 배열은 첫 원소끼리 */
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
