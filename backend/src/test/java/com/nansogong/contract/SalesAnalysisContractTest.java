package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.AgentSalesAnalysisContextResponse;
import com.nansogong.dto.AgentSalesAnalysisResult;
import com.nansogong.model.SalesAnalysisMissing;
import com.nansogong.model.SuggestionType;
import com.nansogong.service.AgentAnalysisServiceContract;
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
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 매출 AI 분석 계약 (#247): contracts/sales-analysis/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python 계약 테스트(#43)도 같은 파일을 읽는다. 칸 이름이 바뀌면 여기서 먼저 깨진다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class SalesAnalysisContractTest {

    private static final Path DIR = Path.of("..", "contracts", "sales-analysis");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;

    @Test
    void 결과_예시는_검증을_통과하고_Java_타입과_같은_모양이다() throws Exception {
        String json = read("result.request.json");
        AgentSalesAnalysisResult parsed = objectMapper.readValue(json, AgentSalesAnalysisResult.class);
        assertThat(validator.validate(parsed)).isEmpty();
        assertSameShape("result", objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        assertThat(parsed.causes()).extracting(AgentSalesAnalysisResult.Cause::kind)
                .containsExactly(AgentSalesAnalysisResult.CauseKind.OBSERVED, AgentSalesAnalysisResult.CauseKind.POSSIBLE);
        assertThat(parsed.actions().get(1).type()).isEqualTo(AgentSalesAnalysisResult.ActionType.REVIEW);
        assertThat(parsed.actions().get(1).suggestionId()).isNull();   // REVIEW 는 제안을 가리키지 않는다
        assertThat(parsed.causes().get(0).category()).isEqualTo(AgentSalesAnalysisResult.AnalysisCategory.SALES_TREND);
        assertThat(parsed.actions().get(0).category()).isEqualTo(AgentSalesAnalysisResult.AnalysisCategory.PROMOTION);
    }

    @Test
    void 맥락_예시는_Java_타입과_같은_모양이고_부족한_자료_코드는_정해진_것만_쓴다() throws Exception {
        String json = read("context.response.json");
        AgentSalesAnalysisContextResponse parsed = objectMapper.readValue(json, AgentSalesAnalysisContextResponse.class);   // 모르는 코드면 실패
        assertSameShape("context", objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        assertThat(parsed.sales().missing()).containsExactly(SalesAnalysisMissing.EXPENSE_UNCONFIRMED, SalesAnalysisMissing.COMPARE_EXPENSE_UNCONFIRMED);
        assertThat(parsed.pendingSuggestions().get(0).suggestionType()).isEqualTo(SuggestionType.COUPON);
    }

    @Test
    void 결과의_부족한_자료는_맥락의_코드를_그대로_옮긴다() throws Exception {
        AgentSalesAnalysisResult parsed = objectMapper.readValue(read("result.request.json"), AgentSalesAnalysisResult.class);
        assertThat(parsed.missing()).containsExactly(SalesAnalysisMissing.SALES_NOT_RECEIVED);
    }

    @Test
    void 작업_입력은_시작할_때_만드는_request_params_와_같다() throws Exception {
        JsonNode input = objectMapper.readTree(read("job.input.json"));
        Map<String, Object> made = AgentAnalysisServiceContract.salesRequestParams(
                LocalDate.of(2026, 11, 1), LocalDate.of(2026, 11, 30), LocalDate.of(2026, 10, 1), LocalDate.of(2026, 10, 31));
        JsonNode madeJson = objectMapper.valueToTree(made);
        assertThat(madeJson).isEqualTo(input);
    }

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /** 칸 이름과 값의 종류가 같은지 본다 (MenuImproveContractTest 와 같은 규칙). null 인 칸은 키만, 배열은 첫 원소끼리 */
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
