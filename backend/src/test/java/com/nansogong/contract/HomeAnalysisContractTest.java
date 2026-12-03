package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.AgentHomeAnalysisContextResponse;
import com.nansogong.dto.AgentHomeAnalysisResult;
import com.nansogong.model.HomeAnalysisMissing;
import com.nansogong.model.SuggestionStatus;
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
 * 홈 AI 분석 계약 (#165): contracts/home-analysis/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python 계약 테스트(#298)도 같은 파일을 읽는다. 칸 이름이 바뀌면 여기서 먼저 깨진다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class HomeAnalysisContractTest {

    private static final Path DIR = Path.of("..", "contracts", "home-analysis");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;

    @Test
    void 결과_예시는_검증을_통과하고_Java_타입과_같은_모양이다() throws Exception {
        String json = read("result.request.json");
        AgentHomeAnalysisResult parsed = objectMapper.readValue(json, AgentHomeAnalysisResult.class);
        assertThat(validator.validate(parsed)).isEmpty();
        assertSameShape("result", objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        assertThat(parsed.tasks().get(0).urgency()).isEqualTo(AgentHomeAnalysisResult.Urgency.URGENT);
        assertThat(parsed.tasks().get(1).type()).isEqualTo(AgentHomeAnalysisResult.TaskType.RECEIVING);
        assertThat(parsed.tasks().get(1).suggestionId()).isNull();   // 입고 확인은 제안을 가리키지 않는다
        assertThat(parsed.conflicts().get(0).kind()).isEqualTo(AgentHomeAnalysisResult.ConflictKind.STOCK_SHORTAGE);
    }

    @Test
    void 맥락_예시는_Java_타입과_같은_모양이고_부족한_자료_코드는_정해진_것만_쓴다() throws Exception {
        String json = read("context.response.json");
        AgentHomeAnalysisContextResponse parsed = objectMapper.readValue(json, AgentHomeAnalysisContextResponse.class);   // 모르는 코드면 실패
        assertSameShape("context", objectMapper.readTree(json), objectMapper.valueToTree(parsed));
        assertThat(parsed.home().missing()).containsExactly(HomeAnalysisMissing.INVENTORY_NOT_INITIALIZED);
        assertThat(parsed.pendingSuggestions()).extracting(AgentHomeAnalysisContextResponse.PendingSuggestion::status)
                .containsExactly(SuggestionStatus.PENDING, SuggestionStatus.NEEDS_FIX);
    }

    @Test
    void 결과는_맥락의_날짜_기준_시각_부족한_자료와_제안_번호를_그대로_쓴다() throws Exception {
        AgentHomeAnalysisContextResponse context = objectMapper.readValue(read("context.response.json"), AgentHomeAnalysisContextResponse.class);
        AgentHomeAnalysisResult result = objectMapper.readValue(read("result.request.json"), AgentHomeAnalysisResult.class);
        assertThat(result.businessDate()).isEqualTo(context.home().businessDate());
        assertThat(result.dataAsOf()).isEqualTo(context.home().dataAsOf());
        assertThat(result.missing()).isEqualTo(context.home().missing());
        Set<Long> pending = context.pendingSuggestions().stream()
                .map(AgentHomeAnalysisContextResponse.PendingSuggestion::suggestionId).collect(Collectors.toSet());
        result.tasks().stream().map(AgentHomeAnalysisResult.Task::suggestionId).filter(id -> id != null)
                .forEach(id -> assertThat(pending).contains(id));
        result.conflicts().forEach(c -> assertThat(pending).contains(c.suggestionId()));
    }

    @Test
    void 작업_입력은_시작할_때_만드는_request_params_와_같다() throws Exception {
        JsonNode input = objectMapper.readTree(read("job.input.json"));
        Map<String, Object> made = AgentAnalysisServiceContract.homeRequestParams(LocalDate.of(2026, 12, 2));
        assertThat((JsonNode) objectMapper.valueToTree(made)).isEqualTo(input);
    }

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /** 칸 이름과 값의 종류가 같은지 본다 (SalesAnalysisContractTest 와 같은 규칙). null 인 칸은 키만, 배열은 첫 원소끼리 */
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
        } else if (expected.isNumber()) {
            assertThat(actual.isNumber()).as(where + " 는 숫자").isTrue();   // 정수 · 소수 표기 차이(1800 · 1800.0)는 같은 숫자로 본다
        } else {
            assertThat(actual.getNodeType()).as(where + " 의 값 종류").isEqualTo(expected.getNodeType());
        }
    }

    private Set<String> keys(JsonNode node) {
        return node.properties().stream().map(Map.Entry::getKey).collect(Collectors.toSet());
    }
}
