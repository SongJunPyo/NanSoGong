package com.nansogong.contract;

import com.nansogong.TestcontainersConfig;
import com.nansogong.dto.AgentSuggestionSaveRequest;
import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponContextResponse;
import com.nansogong.dto.CouponIssue;
import com.nansogong.dto.CouponSettingsResponse;
import com.nansogong.dto.CouponTimeRange;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.dto.SalesHourSales;
import com.nansogong.model.CouponDayOfWeek;
import com.nansogong.model.CouponDiscountType;
import com.nansogong.model.CouponGoal;
import com.nansogong.model.CouponIssueCode;
import com.nansogong.model.SuggestionStatus;
import com.nansogong.model.SuggestionType;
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
import java.time.LocalTime;
import java.time.YearMonth;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 쿠폰 제안 내부 API 계약 (#150): contracts/coupon-suggest/*.json 예시와 Java 타입의 JSON 모양이 같은지 확인한다.
 * Python(pytest)도 같은 파일로 검증하므로, 칸 이름이 바뀌면 여기서 먼저 깨진다.
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class CouponSuggestContractTest {

    private static final Path DIR = Path.of("..", "contracts", "coupon-suggest");

    @Autowired ObjectMapper objectMapper;
    @Autowired Validator validator;

    @Test
    void 검증_요청_예시를_읽을_수_있고_규칙도_통과한다() throws Exception {
        CouponConditionRequest request = objectMapper.readValue(read("validate.request.json"), CouponConditionRequest.class);

        assertThat(request.goal()).isEqualTo(CouponGoal.SLOW_HOURS);
        assertThat(request.menuIds()).containsExactly(10L);
        assertThat(request.discountType()).isEqualTo(CouponDiscountType.AMOUNT);
        // Python 은 Decimal 을 "500" 처럼 문자열로 보낸다 → BigDecimal 로 받아져야 한다
        assertThat(request.discountValue()).isEqualByComparingTo("500");
        assertThat(request.timeRanges().get(0).start()).isEqualTo(LocalTime.of(14, 0));
        assertThat(request.daysOfWeek()).containsExactly(CouponDayOfWeek.MON, CouponDayOfWeek.TUE, CouponDayOfWeek.WED,
                CouponDayOfWeek.THU, CouponDayOfWeek.FRI);
        assertThat(request.usageLimitQty()).isNull();
        assertThat(validator.validate(request)).isEmpty();
    }

    @Test
    void 검증_응답_예시를_Java로_읽고_다시_내보내도_같은_모양이다() throws Exception {
        for (String name : List.of("validate.valid.response.json", "validate.invalid.response.json")) {
            CouponValidateResponse parsed = objectMapper.readValue(read(name), CouponValidateResponse.class);   // 모르는 코드면 실패
            assertSameShape(name, objectMapper.readTree(read(name)), objectMapper.valueToTree(parsed));
        }
        CouponValidateResponse invalid = objectMapper.readValue(read("validate.invalid.response.json"), CouponValidateResponse.class);
        assertThat(invalid.valid()).isFalse();
        assertThat(invalid.issues()).extracting(CouponIssue::code).contains(CouponIssueCode.LOW_MARGIN, CouponIssueCode.OVER_BUDGET);
    }

    @Test
    void Java가_직접_만든_검증_응답도_예시와_같은_모양이다() throws Exception {
        CouponValidateResponse response = new CouponValidateResponse(true, List.of(), new CouponValidateResponse.Calculated(
                List.of(new CouponValidateResponse.MenuCalc(10L, new BigDecimal("4500"), new BigDecimal("500"), new BigDecimal("4000"),
                        new BigDecimal("1350.00"), new BigDecimal("66.3"))),
                new BigDecimal("15000"), new BigDecimal("55000")));
        assertSameShape("java valid", objectMapper.readTree(read("validate.valid.response.json")), objectMapper.valueToTree(response));

        CouponValidateResponse failed = new CouponValidateResponse(false,
                List.of(new CouponIssue(CouponIssueCode.LOW_MARGIN, 10L, "마진이 낮아요"), new CouponIssue(CouponIssueCode.OVER_BUDGET, null, "예산을 넘어요")),
                new CouponValidateResponse.Calculated(List.of(), new BigDecimal("90000"), new BigDecimal("-20000")));
        assertSameShape("java invalid", objectMapper.readTree(read("validate.invalid.response.json")), objectMapper.valueToTree(failed));
    }

    @Test
    void 맥락_응답이_예시와_같은_모양으로_나간다() throws Exception {
        CouponContextResponse response = new CouponContextResponse(
                new CouponSettingsResponse(true, CouponGoal.SLOW_HOURS, new BigDecimal("100000"), List.of(12L),
                        List.of(new CouponTimeRange(LocalTime.of(12, 0), LocalTime.of(13, 0))), 2),
                new CouponContextResponse.SalesPeriod(LocalDate.of(2026, 11, 3), LocalDate.of(2026, 11, 30), 28),
                List.of(new CouponContextResponse.Menu(10L, "카페라떼", "커피", new BigDecimal("4500"), new BigDecimal("1350.00"),
                        new BigDecimal("1575"), 240L)),
                List.of(new SalesHourSales(0, 0, BigDecimal.ZERO)),
                List.of(new CouponContextResponse.WeekdaySales(CouponDayOfWeek.MON, 58, new BigDecimal("259000"), 4, new BigDecimal("14.50"))),
                List.of(new CouponContextResponse.ActiveCoupon(7L, "주말 아침 아메리카노", LocalDate.of(2026, 12, 5), LocalDate.of(2026, 12, 6),
                        List.of(12L), List.of(CouponDayOfWeek.SAT, CouponDayOfWeek.SUN),
                        List.of(new CouponTimeRange(LocalTime.of(8, 0), LocalTime.of(11, 0))))),
                new CouponContextResponse.Budget(YearMonth.of(2026, 12), new BigDecimal("30000"), new BigDecimal("70000")),
                new CouponContextResponse.Precheck(true, List.of()),
                null);
        assertSameShape("context.response", objectMapper.readTree(read("context.response.json")), objectMapper.valueToTree(response));

        // 예시를 Java 로 읽을 수도 있어야 한다 (시간 · 날짜 · 달 형식)
        CouponContextResponse parsed = objectMapper.readValue(read("context.response.json"), CouponContextResponse.class);
        assertThat(parsed.couponSettings().excludedHours().get(0).end()).isEqualTo(LocalTime.of(13, 0));
        assertThat(parsed.budget().month()).isEqualTo(YearMonth.of(2026, 12));
        assertThat(parsed.menus().get(3).unitCost()).isNull();
        assertThat(parsed.menus().get(3).maxUnitDiscount()).isNull();
        assertThat(parsed.salesByHour()).hasSize(24);
        // 요일별 (#258): 월 → 일, 시간대별과 같은 기간이라 주문 수 합이 같다
        assertThat(parsed.salesByWeekday()).extracting(CouponContextResponse.WeekdaySales::dayOfWeek).containsExactly(CouponDayOfWeek.values());
        assertThat(parsed.salesByWeekday().stream().mapToLong(CouponContextResponse.WeekdaySales::orders).sum())
                .isEqualTo(parsed.salesByHour().stream().mapToLong(SalesHourSales::orders).sum());
        assertThat(parsed.salesPeriod().receivedDays()).isEqualTo(28);
        assertThat(objectMapper.valueToTree(response).path("couponSettings").path("excludedHours").get(0).path("start").asString())
                .isEqualTo("12:00");
        assertThat(objectMapper.valueToTree(response).path("budget").path("month").asString()).isEqualTo("2026-12");
    }

    @Test
    void 재생성_맥락과_작업_입력_예시() throws Exception {
        // 재생성 맥락(#195)은 baseSuggestion 만 채워진다. Java 로 읽고 다시 내보내도 같은 모양
        String name = "context.regenerate.response.json";
        CouponContextResponse parsed = objectMapper.readValue(read(name), CouponContextResponse.class);
        assertSameShape(name, objectMapper.readTree(read(name)), objectMapper.valueToTree(parsed));
        assertThat(parsed.baseSuggestion().keySet()).containsExactlyInAnyOrder("suggestionId", "version", "status", "payload", "evidence");
        assertThat(keys(objectMapper.readTree(read(name)))).isEqualTo(keys(objectMapper.readTree(read("context.response.json"))));
        // 기준 제안의 payload 는 검증 요청과 같은 모양이다
        CouponConditionRequest condition = objectMapper.convertValue(parsed.baseSuggestion().get("payload"), CouponConditionRequest.class);
        assertThat(validator.validate(condition)).isEmpty();

        // 작업 입력 (POST /jobs 의 input): CouponSuggestService.regenerate 가 보내는 키
        JsonNode input = objectMapper.readTree(read("job.regenerate.input.json"));
        assertThat(keys(input)).isEqualTo(Set.of("baseSuggestionId", "request"));
        assertThat(input.get("baseSuggestionId").isIntegralNumber()).isTrue();
        assertThat(input.get("request").isString()).isTrue();
    }

    @Test
    void 제안_저장_예시를_읽을_수_있고_상태가_들어온다() throws Exception {
        AgentSuggestionSaveRequest pending = objectMapper.readValue(read("suggestion.pending.request.json"), AgentSuggestionSaveRequest.class);
        assertThat(pending.status()).isEqualTo(SuggestionStatus.PENDING);
        assertThat(pending.suggestionType()).isEqualTo(SuggestionType.COUPON);
        assertThat(validator.validate(pending)).isEmpty();
        // payload 는 검증 요청과 같은 모양이다 (승인 뒤 coupon.conditions 사본이 된다)
        CouponConditionRequest condition = objectMapper.convertValue(pending.payload(), CouponConditionRequest.class);
        assertThat(validator.validate(condition)).isEmpty();

        AgentSuggestionSaveRequest held = objectMapper.readValue(read("suggestion.precheck.request.json"), AgentSuggestionSaveRequest.class);
        assertThat(held.status()).isEqualTo(SuggestionStatus.NEEDS_FIX);
        assertThat(held.payload()).isEmpty();
        assertThat(held.evidence().get("stage")).isEqualTo("PRECHECK");
        assertThat(validator.validate(held)).isEmpty();
    }

    // ---- 도우미 (RecipeDraftContractTest 와 같은 기준) ----

    private String read(String name) throws Exception {
        return Files.readString(DIR.resolve(name));
    }

    /** 칸 이름과 값의 종류가 같은지 본다. 값 자체 · null 칸 내용은 비교하지 않는다. 배열은 첫 원소끼리 */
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
