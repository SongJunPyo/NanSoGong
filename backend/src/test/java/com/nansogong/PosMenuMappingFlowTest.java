package com.nansogong;

import com.nansogong.dto.RecipeSaveRequest;
import com.nansogong.dto.ResolvedMenu;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMappingStatus;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.MenuService;
import com.nansogong.service.RecipeService;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POS 메뉴 연결 흐름 (#94): POS 메뉴 불러오기 → 미연결 목록 · 후보 → 연결 · 제외 → 판매 차감용 resolve 까지.
 * POS 는 가짜 토스플레이스 서버(FakeTossPlace)가 커밋된 목업(mock/mappings/tossplace.json)의 카탈로그 상품을 그대로 돌려준다 (메뉴 5개 · 옵션 선택지 3개).
 * 판매 저장 → 차감까지는 커밋이 필요해서 PosMenuMappingDeductFlowTest 에 따로 둔다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class PosMenuMappingFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeTossPlace POS = new FakeTossPlace();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        POS.register(registry);
    }

    @AfterAll
    static void stop() {
        POS.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired RecipeService recipeService;
    @Autowired MenuService menuService;
    @Autowired JdbcTemplate jdbc;
    @Autowired EntityManager entityManager;

    MockMvc mockMvc;
    Long memberId, storeId, posId;
    Long americanoId, shotId, sizeUpId, latteId, oatId, matchaId, croffleId;
    String base;

    @BeforeEach
    void setUp() {
        POS.reset();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        memberId = newMember();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "연결카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        posId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-MAP-" + storeId, "test/ref")).getId();
        base = "/api/stores/" + storeId + "/integrations/" + posId + "/pos-menu-mappings";

        americanoId = menu("아메리카노");
        shotId = option(americanoId, "샷 추가");
        sizeUpId = option(americanoId, "사이즈 업");
        latteId = menu("카페 라떼");                     // POS 는 '카페라떼' (띄어쓰기만 다름)
        oatId = option(latteId, "오트밀크 변경");
        matchaId = menu("말차라떼");
        croffleId = menu("크로플");
        jdbc.update("UPDATE menu SET sale_status = ? WHERE menu_id = ?", MenuSaleStatus.INACTIVE.name(), croffleId);

        Long beanId = jdbc.queryForObject(
                "INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '원두', 'INGREDIENT', 'G') RETURNING item_id", Long.class, storeId);
        recipeService.saveRecipe(memberId, storeId, americanoId,
                new RecipeSaveRequest(List.of(new RecipeSaveRequest.Line(beanId, new BigDecimal("18"), null))));
    }

    // ---- 불러오기 ----

    @Test
    void 불러오면_메뉴_옵션마다_미연결_행이_생기고_다시_불러와도_연결이_그대로() throws Exception {
        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(8))
                .andExpect(jsonPath("$.renamed").value(0))
                .andExpect(jsonPath("$.total").value(8));

        JsonNode list = list("");
        assertThat(list.at("/counts/unmapped").asInt()).isEqualTo(8);
        assertThat(list.at("/mappings/totalElements").asInt()).isEqualTo(8);
        // 코드(= 이름) 순이고, 기본 메뉴가 그 메뉴의 옵션보다 앞
        assertThat(list.at("/mappings/content/0/posMenuCode").asString()).isEqualTo("말차라떼");
        assertThat(list.at("/mappings/content/2/posMenuCode").asString()).isEqualTo("아메리카노");
        assertThat(list.at("/mappings/content/2/posOptionCode").asString()).isEmpty();
        assertThat(list.at("/mappings/content/3/posOptionCode").asString()).isEqualTo("추가:사이즈업");
        assertThat(row(list, "아메리카노", "추가:샷 추가").get("posMenuName").asString()).isEqualTo("아메리카노");

        map(row(list, "아메리카노", ""), americanoId).andExpect(status().isOk());

        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(0))
                .andExpect(jsonPath("$.renamed").value(0))
                .andExpect(jsonPath("$.total").value(8));
        assertThat(rowCount()).isEqualTo(8);
        assertThat(row(list(""), "아메리카노", "").get("status").asString()).isEqualTo("MAPPED");
    }

    @Test
    void 토스에서_이름이_바뀌면_새_미연결_행이_생기고_옛_행과_사라진_메뉴는_남는다() throws Exception {
        sync();
        map(row(list(""), "아메리카노", ""), americanoId);

        // 코드가 이름이라 이름을 바꾸면 다른 메뉴로 본다 (토스 주문에 상품 id 가 없어서)
        POS.items.set(FakeTossPlace.items(
                FakeTossPlace.item("1", "아메리카노 (ICE)", FakeTossPlace.choice("11", "샷 추가")),
                FakeTossPlace.item("6", "아인슈페너")));
        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(3))
                .andExpect(jsonPath("$.renamed").value(0))
                .andExpect(jsonPath("$.total").value(3));

        JsonNode list = list("");
        assertThat(rowCount()).isEqualTo(11);                                        // 옛 8행도 남는다
        JsonNode americano = row(list, "아메리카노", "");
        assertThat(americano.get("status").asString()).isEqualTo("MAPPED");          // 옛 행 연결은 그대로
        assertThat(americano.get("menuId").asLong()).isEqualTo(americanoId);
        assertThat(row(list, "아메리카노 (ICE)", "").get("status").asString()).isEqualTo("UNMAPPED");
        assertThat(row(list, "아메리카노 (ICE)", "추가:샷 추가").get("posName").asString()).isEqualTo("샷 추가");
        assertThat(row(list, "아인슈페너", "").get("status").asString()).isEqualTo("UNMAPPED");
    }

    @Test
    void 같은_이름의_상품은_한_메뉴로_합치고_옵션을_모은다() throws Exception {
        POS.items.set(FakeTossPlace.items(
                FakeTossPlace.item("1", "아메리카노", FakeTossPlace.choice("11", "샷 추가")),
                FakeTossPlace.item("2", " 아메리카노 ", FakeTossPlace.choice("12", "샷 추가"), FakeTossPlace.choice("13", "사이즈업"))));
        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(3))
                .andExpect(jsonPath("$.total").value(3));
        assertThat(posName("아메리카노", "추가:사이즈업")).isEqualTo("사이즈업");
    }

    @Test
    void POS_가_실패하면_503_응답이_틀리면_502_아무것도_저장하지_않는다() throws Exception {
        for (int failure : new int[]{500, 429, 401}) {                                // 토스 장애 · 호출 제한 · 키 문제
            POS.catalogStatus.set(failure);
            sync().andExpect(status().isServiceUnavailable())
                    .andExpect(jsonPath("$.code").value("POS_MENU_UNAVAILABLE"));
        }
        POS.catalogStatus.set(403);                                                   // 앱 사용 꺼짐은 따로 알려 준다
        sync().andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("POS_MENU_TOSS_APP_NOT_ENABLED"))
                .andExpect(jsonPath("$.message").value("토스 POS 에서 난소공 앱 사용이 꺼져 있어 메뉴를 불러오지 못했어요"));
        POS.catalogStatus.set(200);

        for (String group : new String[]{"{\"id\":\"G1\",\"title\":\"추가\"}",            // 옵션 그룹의 choices 누락 · null · 배열 아님
                "{\"id\":\"G1\",\"title\":\"추가\",\"choices\":null}", "{\"id\":\"G1\",\"title\":\"추가\",\"choices\":{}}"}) {
            POS.items.set("[{\"id\":\"1\",\"title\":\"아메리카노\",\"options\":[" + group + "]}]");
            sync().andExpect(status().isBadGateway());
        }

        POS.items.set(FakeTossPlace.items(FakeTossPlace.item("1", "아메리카노", FakeTossPlace.choice("11", " "))));
        sync().andExpect(status().isBadGateway());                                   // 빈 선택지 이름

        POS.rawCatalog.set("{\"resultType\":\"FAIL\",\"error\":{\"errorCode\":\"5000\",\"reason\":\"x\"}}");
        sync().andExpect(status().isBadGateway());                                   // 200 인데 SUCCESS 가 아님

        POS.rawCatalog.set("{\"resultType\":\"SUCCESS\",\"success\":{}}");
        sync().andExpect(status().isBadGateway());                                   // 상품이 배열이 아님

        POS.rawCatalog.set("not json");
        sync().andExpect(status().isBadGateway());

        assertThat(rowCount()).isZero();
    }

    @Test
    void 카탈로그는_모든_페이지를_읽고_판매_중지_상품과_여러_옵션_그룹의_선택지도_넣는다() throws Exception {
        StringBuilder items = new StringBuilder("[");
        for (int i = 1; i <= 150; i++) {
            items.append(i == 1 ? "" : ",").append(FakeTossPlace.item(String.valueOf(i), "상품 " + i));
        }
        items.append(",{\"id\":\"P151\",\"title\":\"품절 라떼\",\"state\":\"SOLD_OUT\",\"enabled\":false,\"options\":["
                + "{\"id\":\"G1\",\"title\":\"온도\",\"choices\":[{\"id\":\"C1\",\"title\":\"ICE\"},{\"id\":\"C2\",\"title\":\"HOT\"}]},"
                + "{\"id\":\"G2\",\"title\":\"추가\",\"choices\":[{\"id\":\"C3\",\"title\":\"샷\",\"state\":\"SOLD_OUT\",\"enabled\":false}]}]}");
        POS.items.set(items.append("]").toString());

        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(151 + 3))
                .andExpect(jsonPath("$.total").value(151 + 3));
        assertThat(POS.calls.get()).isEqualTo(3);                                     // 100개 + 51개 + 빈 페이지
        assertThat(posName("품절 라떼", "")).isEqualTo("품절 라떼");
        assertThat(posName("품절 라떼", "온도:HOT")).isEqualTo("HOT");               // 옵션 코드 = 그룹:선택지, 이름 = 선택지
        assertThat(posName("품절 라떼", "추가:샷")).isEqualTo("샷");
    }

    @Test
    void 토스가_한_번에_100개보다_적게_줘도_빈_페이지까지_읽는다() throws Exception {
        StringBuilder items = new StringBuilder("[");
        for (int i = 1; i <= 120; i++) {
            items.append(i == 1 ? "" : ",").append(FakeTossPlace.item(String.valueOf(i), "상품 " + i));
        }
        POS.items.set(items.append("]").toString());
        POS.maxPageSize.set(50);                                                      // size=100 을 보내도 50개씩 준다

        sync().andExpect(status().isOk()).andExpect(jsonPath("$.total").value(120));
        assertThat(POS.calls.get()).isEqualTo(4);                                     // 50 + 50 + 20 + 빈 페이지
    }

    @Test
    void 다음_페이지의_choices가_누락되면_앞_페이지도_저장하지_않는다() throws Exception {
        POS.items.set(FakeTossPlace.items(
                FakeTossPlace.item("1", "아메리카노"),
                "{\"id\":\"2\",\"title\":\"카페라떼\",\"options\":[{\"title\":\"추가\"}]}"));
        POS.maxPageSize.set(1);

        sync().andExpect(status().isBadGateway())
                .andExpect(jsonPath("$.code").value("POS_MENU_INVALID_RESPONSE"));

        assertThat(POS.calls.get()).isEqualTo(2);
        assertThat(rowCount()).isZero();
    }

    @Test
    void 코드가_100자를_넘는_상품_선택지만_건너뛰고_나머지와_기존_연결은_그대로다() throws Exception {
        String choiceAtLimit = ":".repeat(48) + "샷";                             // 추가: 3자 + 이스케이프한 선택지 97자
        String codeAtLimit = "추가:" + "\\:".repeat(48) + "샷";
        POS.items.set(FakeTossPlace.items(FakeTossPlace.item("1", "아메리카노", FakeTossPlace.choice("11", choiceAtLimit))));
        sync().andExpect(status().isOk()).andExpect(jsonPath("$.total").value(2));
        JsonNode before = list("");
        map(row(before, "아메리카노", ""), americanoId).andExpect(status().isOk());
        map(row(before, "아메리카노", codeAtLimit), shotId).andExpect(status().isOk());

        POS.items.set(FakeTossPlace.items(
                FakeTossPlace.item("2", "크로플"),
                FakeTossPlace.item("3", "가".repeat(101)),                         // 메뉴 코드 101자: 상품째 건너뜀
                FakeTossPlace.item("1", "아메리카노", FakeTossPlace.choice("11", choiceAtLimit),
                        FakeTossPlace.choice("12", ":".repeat(49)))));               // 원래 이름은 49자지만 코드가 101자: 이 선택지만 건너뜀
        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(1))
                .andExpect(jsonPath("$.total").value(3));

        assertThat(rowCount()).isEqualTo(3);
        JsonNode mapped = row(list(""), "아메리카노", codeAtLimit);
        assertThat(mapped.get("status").asString()).isEqualTo("MAPPED");
        assertThat(mapped.get("menuId").asLong()).isEqualTo(shotId);
    }

    @Test
    void 구분자가_든_이름도_서로_다른_옵션_코드가_되고_choices_빈_배열과_options_없음은_된다() throws Exception {
        POS.items.set("[{\"id\":\"1\",\"title\":\"아메리카노\",\"options\":["
                + "{\"id\":\"G1\",\"title\":\"추가:샷\",\"choices\":[{\"id\":\"C1\",\"title\":\"더블\"}]},"
                + "{\"id\":\"G2\",\"title\":\"추가\",\"choices\":[{\"id\":\"C2\",\"title\":\"샷:더블\"}]},"
                + "{\"id\":\"G3\",\"title\":\"빈 그룹\",\"choices\":[]}]},"
                + "{\"id\":\"2\",\"title\":\"크로플\"}]");

        sync().andExpect(status().isOk()).andExpect(jsonPath("$.total").value(4));  // 메뉴 2 + 선택지 2
        assertThat(posName("아메리카노", "추가\\:샷:더블")).isEqualTo("더블");
        assertThat(posName("아메리카노", "추가:샷\\:더블")).isEqualTo("샷:더블");
        assertThat(posName("크로플", "")).isEqualTo("크로플");
    }

    // ---- 목록 · 후보 ----

    @Test
    void 미연결_행에는_비슷한_이름_후보가_붙고_연결한_메뉴에는_레시피_여부가_붙는다() throws Exception {
        sync();
        JsonNode list = list("?status=UNMAPPED");

        JsonNode latte = row(list, "카페라떼", "");
        assertThat(latte.at("/candidates/0/menuId").asLong()).isEqualTo(latteId);   // 띄어쓰기를 빼고 같은 이름이라 1.0
        assertThat(latte.at("/candidates/0/score").decimalValue()).isEqualByComparingTo("1.000");
        assertThat(row(list, "말차라떼", "").at("/candidates/0/menuId").asLong()).isEqualTo(matchaId);
        assertThat(row(list, "크로플", "").get("candidates")).isEmpty();             // 크로플은 비활성이라 후보에서 빠진다
        assertThat(row(list, "아메리카노", "추가:샷 추가").get("candidates")).isEmpty();         // POS 메뉴가 연결 전이면 옵션 후보 없음

        map(row(list, "아메리카노", ""), americanoId);
        map(row(list, "카페라떼", ""), latteId);
        list = list("");

        assertThat(row(list, "아메리카노", "추가:샷 추가").at("/candidates/0/menuId").asLong()).isEqualTo(shotId);   // 아메리카노의 옵션 중에서만
        assertThat(row(list, "아메리카노", "추가:사이즈업").at("/candidates/0/menuId").asLong()).isEqualTo(sizeUpId); // '사이즈업' ↔ '사이즈 업'
        assertThat(row(list, "아메리카노", "").get("recipeReady").asBoolean()).isTrue();
        assertThat(row(list, "카페라떼", "").get("recipeReady").asBoolean()).isFalse(); // 연결해도 레시피가 없으면 차감되지 않는다
        assertThat(row(list, "카페라떼", "").get("menuName").asString()).isEqualTo("카페 라떼");
        assertThat(row(list, "아메리카노", "추가:샷 추가").get("recipeReady").isNull()).isTrue();
        assertThat(row(list, "아메리카노", "").get("candidates")).isEmpty();              // 연결한 행에는 후보를 주지 않는다

        assertThat(list.at("/counts/mapped").asInt()).isEqualTo(2);
        assertThat(list.at("/counts/unmapped").asInt()).isEqualTo(6);
        assertThat(list("?status=MAPPED").at("/mappings/totalElements").asInt()).isEqualTo(2);
        assertThat(list("?status=MAPPED").at("/counts/unmapped").asInt()).isEqualTo(6);   // 개수는 거른 것과 상관없이 전체
    }

    // ---- 연결 · 제외 · 풀기 ----

    @Test
    void 연결하면_resolve_가_앱_메뉴를_주고_제외한_옵션은_EXCLUDED() throws Exception {
        sync();
        JsonNode list = list("");
        map(row(list, "아메리카노", ""), americanoId).andExpect(jsonPath("$.mapping.menuName").value("아메리카노"));
        map(row(list, "아메리카노", "추가:샷 추가"), shotId).andExpect(jsonPath("$.mapping.status").value("MAPPED"));
        change(row(list, "아메리카노", "추가:사이즈업"), "{\"status\":\"EXCLUDED\"}").andExpect(jsonPath("$.mapping.status").value("EXCLUDED"));
        change(row(list, "크로플", ""), "{\"status\":\"EXCLUDED\"}").andExpect(status().isOk());

        ResolvedMenu americano = menuService.resolve(storeId, posId, "아메리카노", List.of("추가:샷 추가", "추가:사이즈업"));
        assertThat(americano.menuId()).isEqualTo(americanoId);
        assertThat(americano.options()).extracting(ResolvedMenu.ResolvedOption::menuId).containsExactly(shotId, null);
        assertThat(americano.options()).extracting(ResolvedMenu.ResolvedOption::status)
                .containsExactly(PosMappingStatus.MAPPED, PosMappingStatus.EXCLUDED);
        assertThat(americano.complete()).isTrue();
        assertThat(menuService.resolve(storeId, posId, "크로플", List.of()).status()).isEqualTo(PosMappingStatus.EXCLUDED);

        mockMvc.perform(as(get("/api/stores/" + storeId + "/menus"), memberId))
                .andExpect(jsonPath("$[?(@.id == " + americanoId + ")].posConnected").value(true))
                .andExpect(jsonPath("$[?(@.id == " + latteId + ")].posConnected").value(false));
    }

    @Test
    void 기본_메뉴_연결을_바꾸거나_풀면_옵션_연결은_미연결로_제외는_그대로() throws Exception {
        sync();
        JsonNode list = list("");
        map(row(list, "아메리카노", ""), americanoId);
        map(row(list, "아메리카노", "추가:샷 추가"), shotId);
        change(row(list, "아메리카노", "추가:사이즈업"), "{\"status\":\"EXCLUDED\"}");

        long shotRowId = row(list, "아메리카노", "추가:샷 추가").get("mappingId").asLong();
        map(row(list, "아메리카노", ""), americanoId).andExpect(jsonPath("$.resetOptionMappingIds", hasSize(0)));   // 같은 메뉴로 다시: 그대로
        map(row(list, "아메리카노", ""), latteId)
                .andExpect(jsonPath("$.resetOptionMappingIds", hasSize(1)))
                .andExpect(jsonPath("$.resetOptionMappingIds[0]").value(shotRowId));   // 화면이 바로 이 옵션 연결로 이어 준다

        list = list("");
        assertThat(row(list, "아메리카노", "추가:샷 추가").get("status").asString()).isEqualTo("UNMAPPED");
        assertThat(row(list, "아메리카노", "추가:사이즈업").get("status").asString()).isEqualTo("EXCLUDED");

        map(row(list, "아메리카노", ""), americanoId);
        map(row(list, "아메리카노", "추가:샷 추가"), shotId);
        change(row(list, "아메리카노", ""), "{\"status\":\"UNMAPPED\"}").andExpect(jsonPath("$.resetOptionMappingIds", hasSize(1)));
        ResolvedMenu unmapped = menuService.resolve(storeId, posId, "아메리카노", List.of("추가:샷 추가"));
        assertThat(unmapped.status()).isEqualTo(PosMappingStatus.UNMAPPED);
        assertThat(unmapped.complete()).isFalse();                                   // 판매 차감은 NEEDS_FIX
    }

    @Test
    void 옵션_연결_규칙과_요청_검증은_400_그대로() throws Exception {
        sync();
        JsonNode list = list("");
        JsonNode americanoRow = row(list, "아메리카노", "");
        JsonNode shotRow = row(list, "아메리카노", "추가:샷 추가");

        map(shotRow, shotId).andExpect(status().isBadRequest());                     // POS 메뉴가 아직 연결 전
        map(americanoRow, americanoId);
        map(shotRow, oatId).andExpect(status().isBadRequest());                      // 다른 메뉴(라떼)의 옵션
        map(shotRow, americanoId).andExpect(status().isBadRequest());                // 옵션 행에 기본 메뉴
        map(americanoRow, shotId).andExpect(status().isBadRequest());                // 기본 메뉴 행에 옵션
        change(shotRow, "{\"status\":\"MAPPED\"}").andExpect(status().isBadRequest());                       // menuId 없음
        change(shotRow, "{\"status\":\"EXCLUDED\",\"menuId\":" + shotId + "}").andExpect(status().isBadRequest());
        change(shotRow, "{\"menuId\":" + shotId + "}").andExpect(status().isBadRequest());                  // status 없음 (@NotNull)
        change(shotRow, "{\"status\":\"DELETED\"}").andExpect(status().isBadRequest());                     // 없는 상태

        Long otherMember = newMember();
        Long otherStore = storeRepository.save(Store.create(otherMember, "%09d1".formatted(otherMember), "남의카페", "남", LocalDate.of(2026, 1, 1))).getId();
        Long theirMenu = menuRepository.save(Menu.create(otherStore, "아메리카노", "커피", new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        map(americanoRow, theirMenu).andExpect(status().isBadRequest());             // 남의 매장 메뉴

        JsonNode after = list("");
        assertThat(row(after, "아메리카노", "").get("menuId").asLong()).isEqualTo(americanoId);
        assertThat(row(after, "아메리카노", "추가:샷 추가").get("status").asString()).isEqualTo("UNMAPPED");
    }

    @Test
    void 목록_한_페이지는_최대_100행() throws Exception {
        StringBuilder menus = new StringBuilder("[");
        for (int i = 1; i <= 120; i++) {
            menus.append(i == 1 ? "" : ",").append(FakeTossPlace.item("N" + String.format("%03d", i), "신메뉴 " + i));
        }
        POS.items.set(menus.append("]").toString());
        sync().andExpect(jsonPath("$.added").value(120));

        mockMvc.perform(as(get(base).param("size", "2000"), memberId))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.mappings.size").value(100))
                .andExpect(jsonPath("$.mappings.content", hasSize(100)))
                .andExpect(jsonPath("$.mappings.totalElements").value(120));
    }

    @Test
    void 연결을_해제한_POS_연동은_불러오기_409_연결_수정은_된다() throws Exception {
        sync();
        JsonNode americanoRow = row(list(""), "아메리카노", "");
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED', disconnected_at = now() WHERE integration_id = ?", posId);
        entityManager.clear();   // 테스트는 한 트랜잭션이라 앞에서 읽은 연동 엔티티 대신 DB 의 해제 상태를 읽게 한다
        POS.calls.set(0);

        sync().andExpect(status().isConflict());
        assertThat(POS.calls.get()).isZero();                                       // POS 를 부르기 전에 막는다
        map(americanoRow, americanoId).andExpect(status().isOk());                  // 지난 판매의 NEEDS_FIX 를 고칠 때 필요
        assertThat(rowCount()).isEqualTo(8);
    }

    // ---- 권한 ----

    @Test
    void 남의_매장은_403_POS_가_아닌_연동은_400_다른_연동의_행은_404() throws Exception {
        sync();
        Long mappingId = row(list(""), "아메리카노", "").get("mappingId").asLong();
        POS.calls.set(0);

        Long intruder = newMember();
        mockMvc.perform(as(post(base + "/sync"), intruder)).andExpect(status().isForbidden());
        mockMvc.perform(as(get(base), intruder)).andExpect(status().isForbidden());
        mockMvc.perform(as(put(base + "/" + mappingId), intruder).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"EXCLUDED\"}"))
                .andExpect(status().isForbidden());
        assertThat(POS.calls.get()).isZero();                                            // 권한 확인이 POS 호출보다 먼저

        Long bankId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.OPEN_BANKING, "OB-MAP-" + storeId, "test/bank")).getId();
        mockMvc.perform(as(post("/api/stores/" + storeId + "/integrations/" + bankId + "/pos-menu-mappings/sync"), memberId))
                .andExpect(status().isBadRequest());

        Long intruderStore = storeRepository.save(Store.create(intruder, "%09d1".formatted(intruder), "남의카페", "남", LocalDate.of(2026, 1, 1))).getId();
        mockMvc.perform(as(get("/api/stores/" + intruderStore + "/integrations/" + posId + "/pos-menu-mappings"), intruder))
                .andExpect(status().isBadRequest());                                 // 자기 매장 주소에 남의 연동 번호

        Long secondPosId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-MAP2-" + storeId, "test/ref-2")).getId();
        mockMvc.perform(as(put("/api/stores/" + storeId + "/integrations/" + secondPosId + "/pos-menu-mappings/" + mappingId), memberId)
                        .contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"EXCLUDED\"}"))
                .andExpect(status().isNotFound());                                   // 다른 POS 연동의 행
        assertThat(row(list(""), "아메리카노", "").get("status").asString()).isEqualTo("UNMAPPED");
    }

    // ---- 도우미 ----

    private String posName(String posMenuCode, String posOptionCode) {
        return jdbc.queryForObject("SELECT pos_name FROM pos_menu_mapping WHERE integration_id = ? AND pos_menu_code = ? AND pos_option_code = ?",
                String.class, posId, posMenuCode, posOptionCode);
    }

    private ResultActions sync() throws Exception {
        return mockMvc.perform(as(post(base + "/sync"), memberId));
    }

    private JsonNode list(String query) throws Exception {
        String body = mockMvc.perform(as(get(base + query + (query.isEmpty() ? "?" : "&") + "size=100"), memberId))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JSON.readTree(body);
    }

    private ResultActions map(JsonNode row, Long menuId) throws Exception {
        return change(row, "{\"status\":\"MAPPED\",\"menuId\":" + menuId + "}");
    }

    private ResultActions change(JsonNode row, String body) throws Exception {
        return mockMvc.perform(as(put(base + "/" + row.get("mappingId").asLong()), memberId)
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, Long asMemberId) {
        return request.with(jwt().jwt(j -> j.subject(String.valueOf(asMemberId))));
    }

    /** 목록에서 (POS 메뉴 코드, 옵션 코드) 행 하나 */
    private static JsonNode row(JsonNode list, String posMenuCode, String posOptionCode) {
        for (JsonNode row : list.at("/mappings/content")) {
            if (row.get("posMenuCode").asString().equals(posMenuCode) && row.get("posOptionCode").asString().equals(posOptionCode)) {
                return row;
            }
        }
        throw new AssertionError("목록에 없음: " + posMenuCode + " / " + posOptionCode);
    }

    private int rowCount() {
        return jdbc.queryForObject("SELECT count(*) FROM pos_menu_mapping WHERE integration_id = ?", Integer.class, posId);
    }

    private Long menu(String name) {
        return menuRepository.save(Menu.create(storeId, name, "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();
    }

    private Long option(Long parentId, String name) {
        return menuRepository.save(Menu.createOption(storeId, parentId, name, new BigDecimal("500"), MenuSource.MANUAL)).getId();
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("p" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }
}
