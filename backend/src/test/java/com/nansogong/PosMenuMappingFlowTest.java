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
import com.sun.net.httpserver.HttpServer;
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

import java.io.IOException;
import java.io.UncheckedIOException;
import java.math.BigDecimal;
import java.net.InetSocketAddress;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POS 메뉴 연결 흐름 (#94): POS 메뉴 불러오기 → 미연결 목록 · 후보 → 연결 · 제외 → 판매 차감용 resolve 까지.
 * POS 는 가짜 HTTP 서버가 커밋된 목업(mock/mappings/pos.json)의 GET /pos/v1/menus 응답을 그대로 돌려준다 (메뉴 5개 · 옵션 3개).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class PosMenuMappingFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String MOCK_MENUS = mockMenusBody();
    private static final AtomicReference<String> BODY = new AtomicReference<>(MOCK_MENUS);
    private static final AtomicInteger STATUS = new AtomicInteger(200);
    private static final AtomicInteger CALLS = new AtomicInteger();
    private static final HttpServer POS = fakePos();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.external.pos-base-url", () -> "http://127.0.0.1:" + POS.getAddress().getPort() + "/pos/v1");
    }

    @AfterAll
    static void stop() {
        POS.stop(0);
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired RecipeService recipeService;
    @Autowired MenuService menuService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId, posId;
    Long americanoId, shotId, sizeUpId, latteId, oatId, matchaId, croffleId;
    String base;

    @BeforeEach
    void setUp() {
        BODY.set(MOCK_MENUS);
        STATUS.set(200);
        CALLS.set(0);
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
        JsonNode first = list.at("/mappings/content/0");
        assertThat(first.get("posMenuCode").asString()).isEqualTo("M001");
        assertThat(first.get("posOptionCode").asString()).isEmpty();               // 기본 메뉴가 그 메뉴의 옵션보다 앞
        assertThat(row(list, "M001", "O001").get("posMenuName").asString()).isEqualTo("아메리카노");

        map(row(list, "M001", ""), americanoId).andExpect(status().isOk());

        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(0))
                .andExpect(jsonPath("$.renamed").value(0))
                .andExpect(jsonPath("$.total").value(8));
        assertThat(rowCount()).isEqualTo(8);
        assertThat(row(list(""), "M001", "").get("status").asString()).isEqualTo("MAPPED");
    }

    @Test
    void POS_이름이_바뀌면_이름만_고치고_새_메뉴는_더하고_사라진_메뉴는_남긴다() throws Exception {
        sync();
        map(row(list(""), "M001", ""), americanoId);

        BODY.set("""
                {"menus":[
                  {"posMenuId":"M001","name":"아메리카노 (ICE)","options":[{"posOptionId":"O001","name":"샷 추가"}]},
                  {"posMenuId":"M006","name":"아인슈페너"}
                ]}""");
        sync().andExpect(status().isOk())
                .andExpect(jsonPath("$.added").value(1))
                .andExpect(jsonPath("$.renamed").value(1))
                .andExpect(jsonPath("$.total").value(3));

        JsonNode list = list("");
        assertThat(rowCount()).isEqualTo(9);                                         // 사라진 M002 ~ M005 · O002 · O003 도 남는다
        JsonNode americano = row(list, "M001", "");
        assertThat(americano.get("posName").asString()).isEqualTo("아메리카노 (ICE)");
        assertThat(americano.get("status").asString()).isEqualTo("MAPPED");          // 연결은 그대로
        assertThat(americano.get("menuId").asLong()).isEqualTo(americanoId);
        assertThat(row(list, "M006", "").get("status").asString()).isEqualTo("UNMAPPED");
    }

    @Test
    void POS_가_실패하면_503_응답이_틀리면_502_아무것도_저장하지_않는다() throws Exception {
        STATUS.set(500);
        sync().andExpect(status().isServiceUnavailable());

        STATUS.set(200);
        BODY.set("""
                {"menus":[{"posMenuId":"M001","name":"아메리카노"},{"posMenuId":"M001","name":"아이스 아메리카노"}]}""");
        sync().andExpect(status().isBadGateway());                                   // 같은 메뉴 코드 두 번

        BODY.set("{\"menus\":[{\"posMenuId\":\"M001\",\"name\":\"" + "가".repeat(101) + "\"}]}");
        sync().andExpect(status().isBadGateway());                                   // 이름 100자 초과: 일부만 저장하지 않는다

        BODY.set("{\"menus\":[{\"posMenuId\":\"M001\",\"name\":\"아메리카노\",\"options\":[{\"posOptionId\":\" \",\"name\":\"샷\"}]}]}");
        sync().andExpect(status().isBadGateway());                                   // 빈 옵션 코드

        BODY.set("not json");
        sync().andExpect(status().isBadGateway());

        assertThat(rowCount()).isZero();
    }

    // ---- 목록 · 후보 ----

    @Test
    void 미연결_행에는_비슷한_이름_후보가_붙고_연결한_메뉴에는_레시피_여부가_붙는다() throws Exception {
        sync();
        JsonNode list = list("?status=UNMAPPED");

        JsonNode latte = row(list, "M002", "");
        assertThat(latte.at("/candidates/0/menuId").asLong()).isEqualTo(latteId);   // 띄어쓰기를 빼고 같은 이름이라 1.0
        assertThat(latte.at("/candidates/0/score").decimalValue()).isEqualByComparingTo("1.000");
        assertThat(row(list, "M003", "").at("/candidates/0/menuId").asLong()).isEqualTo(matchaId);
        assertThat(row(list, "M005", "").get("candidates")).isEmpty();             // 크로플은 비활성이라 후보에서 빠진다
        assertThat(row(list, "M001", "O001").get("candidates")).isEmpty();         // POS 메뉴가 연결 전이면 옵션 후보 없음

        map(row(list, "M001", ""), americanoId);
        map(row(list, "M002", ""), latteId);
        list = list("");

        assertThat(row(list, "M001", "O001").at("/candidates/0/menuId").asLong()).isEqualTo(shotId);   // 아메리카노의 옵션 중에서만
        assertThat(row(list, "M001", "O002").at("/candidates/0/menuId").asLong()).isEqualTo(sizeUpId); // '사이즈업' ↔ '사이즈 업'
        assertThat(row(list, "M001", "").get("recipeReady").asBoolean()).isTrue();
        assertThat(row(list, "M002", "").get("recipeReady").asBoolean()).isFalse(); // 연결해도 레시피가 없으면 차감되지 않는다
        assertThat(row(list, "M002", "").get("menuName").asString()).isEqualTo("카페 라떼");
        assertThat(row(list, "M001", "O001").get("recipeReady").isNull()).isTrue();
        assertThat(row(list, "M001", "").get("candidates")).isEmpty();              // 연결한 행에는 후보를 주지 않는다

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
        map(row(list, "M001", ""), americanoId).andExpect(jsonPath("$.mapping.menuName").value("아메리카노"));
        map(row(list, "M001", "O001"), shotId).andExpect(jsonPath("$.mapping.status").value("MAPPED"));
        change(row(list, "M001", "O002"), "{\"status\":\"EXCLUDED\"}").andExpect(jsonPath("$.mapping.status").value("EXCLUDED"));
        change(row(list, "M005", ""), "{\"status\":\"EXCLUDED\"}").andExpect(status().isOk());

        ResolvedMenu americano = menuService.resolve(storeId, posId, "M001", List.of("O001", "O002"));
        assertThat(americano.menuId()).isEqualTo(americanoId);
        assertThat(americano.options()).extracting(ResolvedMenu.ResolvedOption::menuId).containsExactly(shotId, null);
        assertThat(americano.options()).extracting(ResolvedMenu.ResolvedOption::status)
                .containsExactly(PosMappingStatus.MAPPED, PosMappingStatus.EXCLUDED);
        assertThat(americano.complete()).isTrue();
        assertThat(menuService.resolve(storeId, posId, "M005", List.of()).status()).isEqualTo(PosMappingStatus.EXCLUDED);

        mockMvc.perform(as(get("/api/stores/" + storeId + "/menus"), memberId))
                .andExpect(jsonPath("$[?(@.id == " + americanoId + ")].posConnected").value(true))
                .andExpect(jsonPath("$[?(@.id == " + latteId + ")].posConnected").value(false));
    }

    @Test
    void 기본_메뉴_연결을_바꾸거나_풀면_옵션_연결은_미연결로_제외는_그대로() throws Exception {
        sync();
        JsonNode list = list("");
        map(row(list, "M001", ""), americanoId);
        map(row(list, "M001", "O001"), shotId);
        change(row(list, "M001", "O002"), "{\"status\":\"EXCLUDED\"}");

        map(row(list, "M001", ""), americanoId).andExpect(jsonPath("$.resetOptionCount").value(0));   // 같은 메뉴로 다시: 그대로
        map(row(list, "M001", ""), latteId).andExpect(jsonPath("$.resetOptionCount").value(1));

        list = list("");
        assertThat(row(list, "M001", "O001").get("status").asString()).isEqualTo("UNMAPPED");
        assertThat(row(list, "M001", "O002").get("status").asString()).isEqualTo("EXCLUDED");

        map(row(list, "M001", ""), americanoId);
        map(row(list, "M001", "O001"), shotId);
        change(row(list, "M001", ""), "{\"status\":\"UNMAPPED\"}").andExpect(jsonPath("$.resetOptionCount").value(1));
        ResolvedMenu unmapped = menuService.resolve(storeId, posId, "M001", List.of("O001"));
        assertThat(unmapped.status()).isEqualTo(PosMappingStatus.UNMAPPED);
        assertThat(unmapped.complete()).isFalse();                                   // 판매 차감은 NEEDS_FIX
    }

    @Test
    void 옵션_연결_규칙과_요청_검증은_400_그대로() throws Exception {
        sync();
        JsonNode list = list("");
        JsonNode americanoRow = row(list, "M001", "");
        JsonNode shotRow = row(list, "M001", "O001");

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
        assertThat(row(after, "M001", "").get("menuId").asLong()).isEqualTo(americanoId);
        assertThat(row(after, "M001", "O001").get("status").asString()).isEqualTo("UNMAPPED");
    }

    // ---- 권한 ----

    @Test
    void 남의_매장은_403_POS_가_아닌_연동은_400_다른_연동의_행은_404() throws Exception {
        sync();
        Long mappingId = row(list(""), "M001", "").get("mappingId").asLong();
        CALLS.set(0);

        Long intruder = newMember();
        mockMvc.perform(as(post(base + "/sync"), intruder)).andExpect(status().isForbidden());
        mockMvc.perform(as(get(base), intruder)).andExpect(status().isForbidden());
        mockMvc.perform(as(put(base + "/" + mappingId), intruder).contentType(MediaType.APPLICATION_JSON).content("{\"status\":\"EXCLUDED\"}"))
                .andExpect(status().isForbidden());
        assertThat(CALLS.get()).isZero();                                            // 권한 확인이 POS 호출보다 먼저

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
        assertThat(row(list(""), "M001", "").get("status").asString()).isEqualTo("UNMAPPED");
    }

    // ---- 도우미 ----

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

    /** 커밋된 목업의 GET /pos/v1/menus 응답 본문 */
    private static String mockMenusBody() {
        try {
            JsonNode mappings = JSON.readTree(Files.readString(Path.of("..", "mock", "mappings", "pos.json"), StandardCharsets.UTF_8)).get("mappings");
            for (JsonNode mapping : mappings) {
                if ("/pos/v1/menus".equals(mapping.at("/request/urlPath").asString()) && "GET".equals(mapping.at("/request/method").asString())) {
                    return mapping.at("/response/jsonBody").toString();
                }
            }
            throw new IllegalStateException("목업에 GET /pos/v1/menus 가 없습니다");
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }

    private static HttpServer fakePos() {
        try {
            HttpServer server = HttpServer.create(new InetSocketAddress("127.0.0.1", 0), 0);
            server.createContext("/pos/v1/menus", exchange -> {
                CALLS.incrementAndGet();
                byte[] bytes = BODY.get().getBytes(StandardCharsets.UTF_8);
                exchange.getResponseHeaders().add("Content-Type", "application/json");
                exchange.sendResponseHeaders(STATUS.get(), bytes.length);
                exchange.getResponseBody().write(bytes);
                exchange.close();
            });
            server.start();
            return server;
        } catch (IOException e) {
            throw new UncheckedIOException(e);
        }
    }
}
