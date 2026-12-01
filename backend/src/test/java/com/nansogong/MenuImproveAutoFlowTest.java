package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.MenuImproveAutoJob;
import com.nansogong.service.MenuImproveAutoService;
import net.javacrumbs.shedlock.core.LockProvider;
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
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import tools.jackson.databind.node.ObjectNode;

import java.math.BigDecimal;
import java.sql.Timestamp;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 메뉴 개선 정기 자동 추천 (#193): 후보 순서대로 매장당 3개까지 · 같은 상황이면 다시 만들지 않음 · 원가가 바뀌면 다시.
 * 작업 시작이 작업 행을 따로 커밋하므로 @Transactional 없이 실제로 커밋한다 (회원 · 매장은 테스트마다 새로). Python 은 가짜다.
 *
 * 매장 품목: 우유 ML 10원 · 시럽 ML 5원 (모두 하루 전부터). 기본 목표 원가율 30%.
 * 메뉴 (판매가 4,000원): A 우유 300 + 시럽 10 = 3,050 (76.3%) · B 우유 200 (50%) · C 우유 150 (37.5%) · D 우유 130 (32.5%) · E 우유 100 (25%, 후보 아님)
 */
@SpringBootTest(properties = "app.internal.token=" + MenuImproveAutoFlowTest.INTERNAL)
@Import(TestcontainersConfig.class)
class MenuImproveAutoFlowTest {

    static final String TOKEN = "test-ai-service-token";
    static final String INTERNAL = "test-internal-token";
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final FakeAiService AI = new FakeAiService();

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.ai-service.base-url", AI::baseUrl);
        registry.add("app.ai-service.token", () -> TOKEN);
    }

    @AfterAll
    static void stop() {
        AI.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired MenuImproveAutoService autoService;
    @Autowired LockProvider lockProvider;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long storeId, milk, syrup, a, b, c, d, e;

    @BeforeEach
    void setUp() {
        AI.reset();
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Long memberId = memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d7".formatted(memberId), "자동카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        milk = item("우유", "10");
        syrup = item("시럽", "5");
        a = menu("A", milk, "300");
        recipe(a, syrup, "10");
        b = menu("B", milk, "200");
        c = menu("C", milk, "150");
        d = menu("D", milk, "130");
        e = menu("E", milk, "100");
    }

    @Test
    void 후보_순서대로_매장당_3개까지_요청자_없이_시작한다() {
        assertThat(autoService.runStore(storeId)).isEqualTo(3);
        assertThat(startedMenuIds()).containsExactly(a, b, c);                       // 목표를 많이 넘은 순, D 는 다음 회차
        assertThat(AI.calls.get()).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM ai_job WHERE store_id = ? AND requested_by_member_id IS NULL", Long.class, storeId))
                .isEqualTo(3L);                                                           // 정기 작업이라 요청자가 없다

        assertThat(autoService.runStore(storeId)).isEqualTo(1);                       // A · B · C 는 진행 중 → 새로 만들지 않고 D 만
        assertThat(startedMenuIds()).containsExactly(a, b, c, d);
        assertThat(AI.calls.get()).isEqualTo(4);
    }

    @Test
    void 받은_추천과_원가_목표가_같으면_다시_만들지_않고_원가가_바뀌면_다시_만든다() throws Exception {
        autoService.runStore(storeId);
        autoService.runStore(storeId);                                                 // A · B · C · D 시작
        for (Long jobId : activeJobIds()) {
            completeLikePython(jobId);                                                 // 요청자 없는 작업도 맥락 · 저장이 된다
        }
        AI.reset();

        assertThat(autoService.runStore(storeId)).isZero();                           // 모두 같은 상황
        assertThat(AI.calls.get()).isZero();

        cost(syrup, "8", Instant.now().minusSeconds(1));                               // A 만 시럽을 쓴다 → A 원가가 바뀜
        assertThat(autoService.runStore(storeId)).isEqualTo(1);
        assertThat(JSON.readTree(AI.bodies.get(0)).at("/input/menuId").asLong()).isEqualTo(a);

        // 목표 원가율을 바꾸면 모든 후보의 상황이 바뀐다 (B · C · D 는 목표 40% 에서도 후보인 B 만 남는다: 50% > 40%)
        jdbc.update("INSERT INTO menu_setting (store_id, target_cost_rate) VALUES (?, 40)", storeId);
        AI.reset();
        assertThat(autoService.runStore(storeId)).isEqualTo(1);                       // A 는 진행 중, C · D 는 이제 후보가 아님
        assertThat(JSON.readTree(AI.bodies.get(0)).at("/input/menuId").asLong()).isEqualTo(b);
    }

    @Test
    void 같은_회차를_다시_돌려도_잠금이_남아_있어_매장당_3개를_넘지_않는다() {
        // 서버 두 대가 같은 05:00 회차를 차례로 돈 상황 (#200 리뷰 2): 앞 실행이 끝나도 잠금을 30분 유지한다
        String lock = "menuImproveAutoTest-" + UUID.randomUUID();
        MenuImproveAutoJob first = new MenuImproveAutoJob(autoService, lockProvider, lock);
        MenuImproveAutoJob second = new MenuImproveAutoJob(autoService, lockProvider, lock);
        try {
            assertThat(first.runLocked()).isPresent();
            assertThat(second.runLocked()).isEmpty();                                 // 같은 회차는 다시 돌지 않는다
            assertThat(startedMenuIds()).containsExactly(a, b, c);                     // D 까지 만들지 않는다
        } finally {
            first.destroy();
            second.destroy();
        }
    }

    @Test
    void 정기_작업은_전용_스레드로_넘기고_바로_돌아온다() throws Exception {
        // AI 접수가 늦어도 다른 정기 작업(같은 스케줄러 스레드)이 밀리지 않게 (#200 리뷰 1)
        CountDownLatch release = new CountDownLatch(1);
        CountDownLatch called = new CountDownLatch(1);
        AI.beforeReply.set(() -> {
            called.countDown();
            try {
                release.await(10, TimeUnit.SECONDS);
            } catch (InterruptedException e) {
                Thread.currentThread().interrupt();
            }
        });
        MenuImproveAutoJob job = new MenuImproveAutoJob(autoService, lockProvider, "menuImproveAutoTest-" + UUID.randomUUID());
        try {
            long begin = System.nanoTime();
            job.trigger();
            assertThat(Duration.ofNanos(System.nanoTime() - begin)).isLessThan(Duration.ofSeconds(1));   // AI 응답을 기다리지 않는다
            assertThat(called.await(10, TimeUnit.SECONDS)).isTrue();                  // 전용 스레드에서 AI 접수 중 (응답이 멈춰 있음)
            job.trigger();                                                             // 앞 회차가 도는 중이면 넘기지 않는다
            release.countDown();
            long deadline = System.nanoTime() + Duration.ofSeconds(20).toNanos();
            while (startedMenuIds().size() < 3 && System.nanoTime() < deadline) {
                Thread.sleep(100);
            }
            assertThat(startedMenuIds()).containsExactly(a, b, c);
        } finally {
            release.countDown();
            job.destroy();
        }
    }

    @Test
    void 추천만으로_메뉴와_판매가는_바뀌지_않는다() {
        autoService.runStore(storeId);
        assertThat(jdbc.queryForList("SELECT price FROM menu WHERE store_id = ?", BigDecimal.class, storeId))
                .allSatisfy(price -> assertThat(price).isEqualByComparingTo("4000"));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM menu WHERE store_id = ?", Long.class, storeId)).isEqualTo(5L);
    }

    // ---- 도우미 ----

    /** Python 처럼 맥락을 읽고 그 값을 근거로 제안을 저장한 뒤 작업을 끝낸다 */
    private void completeLikePython(Long jobId) throws Exception {
        String body = mvc.perform(get("/internal/ai-jobs/" + jobId + "/menu-improve-context").header("X-Internal-Token", INTERNAL))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        JsonNode ctx = JSON.readTree(body);
        long menuId = ctx.at("/target/menuId").asLong();
        ObjectNode evidence = JSON.createObjectNode();
        for (String key : List.of("baseDate", "comparedDate", "target", "lines")) {
            evidence.set(key, ctx.get(key));
        }
        ObjectNode request = JSON.createObjectNode();
        request.put("workflowKey", "menu-improve:menu:" + menuId);
        request.put("suggestionType", "MENU");
        request.put("title", "메뉴 개선 추천");
        request.putObject("payload").put("menuId", menuId).put("direction", "원가율이 목표보다 높아요").putNull("suggestedName");
        request.set("evidence", evidence);
        mvc.perform(post("/internal/ai-jobs/" + jobId + "/suggestions").header("X-Internal-Token", INTERNAL)
                        .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(request)))
                .andExpect(status().isOk());
        jdbc.update("UPDATE ai_job SET status = 'SUCCEEDED', finished_at = now() WHERE ai_job_id = ?", jobId);
    }

    private List<Long> startedMenuIds() {
        return jdbc.queryForList("SELECT (request_params->>'menuId')::bigint FROM ai_job WHERE store_id = ? AND job_type = 'MENU_IMPROVE_SUGGEST' ORDER BY ai_job_id",
                Long.class, storeId);
    }

    private List<Long> activeJobIds() {
        return jdbc.queryForList("SELECT ai_job_id FROM ai_job WHERE store_id = ? AND status IN ('PENDING', 'RUNNING') ORDER BY ai_job_id", Long.class, storeId);
    }

    private Long item(String name, String unitCost) {
        Long id = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, ?, 'INGREDIENT', 'ML') RETURNING item_id",
                Long.class, storeId, name);
        cost(id, unitCost, Instant.now().minus(Duration.ofDays(1)));
        return id;
    }

    private void cost(Long itemId, String unitCost, Instant from) {
        jdbc.update("INSERT INTO item_cost (store_id, item_id, unit_cost, effective_from, source, created_at) VALUES (?, ?, ?, ?, 'MANUAL', now())",
                storeId, itemId, new BigDecimal(unitCost), Timestamp.from(from));
    }

    private Long menu(String name, Long itemId, String quantity) {
        Long id = menuRepository.save(Menu.create(storeId, name, null, new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        recipe(id, itemId, quantity);
        return id;
    }

    private void recipe(Long menuId, Long itemId, String quantity) {
        jdbc.update("INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from) VALUES (?, ?, ?, ?, 'ALL', 'OWNER', ?)",
                storeId, menuId, itemId, new BigDecimal(quantity), Timestamp.from(Instant.now().minus(Duration.ofDays(1))));
    }
}
