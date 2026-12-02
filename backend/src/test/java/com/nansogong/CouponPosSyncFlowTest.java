package com.nansogong;

import com.nansogong.model.InventoryItem;
import com.nansogong.model.ItemCost;
import com.nansogong.model.ItemCostSource;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.RecipeAppliesTo;
import com.nansogong.model.RecipeItem;
import com.nansogong.model.RecipeSource;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.CouponPosSyncService;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 승인한 쿠폰의 POS 등록 · 결과 반영 · 확인 · 재시도 (구현-2-8 ②, #227). POS 는 가짜 서버(FakePosCoupons)라 실제 POS 호출은 없다.
 * 1분 작업 대신 CouponPosSyncService.runOnce(시각)를 직접 불러 회차를 진행한다 (테스트 설정에서 작업은 꺼져 있다).
 */
@SpringBootTest(properties = {"app.inventory.deduct-job-enabled=false", "app.external.read-timeout=1s"})
@Import(TestcontainersConfig.class)
class CouponPosSyncFlowTest {

    private static final FakePosCoupons POS = new FakePosCoupons();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        registry.add("app.external.pos-base-url", POS::baseUrl);
    }

    @AfterAll
    static void stop() {
        POS.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menus;
    @Autowired InventoryItemRepository items;
    @Autowired ItemCostRepository costs;
    @Autowired RecipeItemRepository recipes;
    @Autowired CouponPosSyncService syncService;
    @Autowired com.nansogong.service.ApprovalService approvalService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, posId, latteId;

    @BeforeEach
    void setUp() {
        POS.reset();
        // 다른 테스트가 남긴 보낼 · 확인할 실행은 이 테스트 회차에서 빼 둔다 (회차는 DB 전체를 집는다)
        jdbc.update("UPDATE execution SET exec_status = 'MANUALLY_CLOSED' WHERE exec_status IN ('PENDING', 'RUNNING', 'CHECKING')");
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "동기화카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        posId = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now()) RETURNING integration_id
                """, Long.class, storeId, "TP-" + UUID.randomUUID());
        // 보내기 직전 재검증(승인 때와 같은 계산)을 통과하는 매장: 라떼 원가 950 → 1개 할인 상한 1,775, 운영 설정 저장
        latteId = menus.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        Instant since = Instant.parse("2020-01-01T00:00:00Z");
        Long milk = items.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        Long bean = items.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        costs.save(ItemCost.create(storeId, milk, new BigDecimal("2.5"), since, ItemCostSource.MANUAL, null));
        costs.save(ItemCost.create(storeId, bean, new BigDecimal("25"), since, ItemCostSource.MANUAL, null));
        recipes.save(RecipeItem.create(storeId, latteId, milk, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        recipes.save(RecipeItem.create(storeId, latteId, bean, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        jdbc.update("UPDATE store SET coupon_settings = ?::jsonb WHERE store_id = ?",
                "{\"goal\":\"SLOW_HOURS\",\"monthlyBudget\":100000,\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":2}", storeId);
    }

    @Test
    void 등록되면_SYNCED_POS_쿠폰_번호를_남기고_같은_실행은_한_번만_보낸다() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));

        syncService.runOnce(Instant.now());

        assertThat(POS.posts.get()).isEqualTo(1);
        assertThat(POS.postedKeys).containsExactly(c.key);                  // Idempotency-Key = execution.idempotency_key
        assertThat(POS.postedBodies.get(0)).contains("\"couponId\":" + c.couponId);
        String code = POS.registered.get(c.key);
        owner(get(syncUrl(c))).andExpect(status().isOk())
                .andExpect(jsonPath("$.posSyncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.posCouponCode").value(code))
                .andExpect(jsonPath("$.executionStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.posSyncedAt").isNotEmpty());
        assertThat(exec(c, "external_ref")).isEqualTo(code);

        syncService.runOnce(Instant.now().plus(Duration.ofMinutes(5)));      // 다음 회차들: 다시 보내지 않는다
        assertThat(POS.posts.get()).isEqualTo(1);
        assertThat(POS.gets.get()).isZero();
    }

    @Test
    void POS_미지원_422는_UNSUPPORTED_재시도는_409() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        POS.mode.set(FakePosCoupons.Mode.UNSUPPORTED);

        syncService.runOnce(Instant.now());

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("UNSUPPORTED"))
                .andExpect(jsonPath("$.executionStatus").value("FAILED"))
                .andExpect(jsonPath("$.message").value("이 POS 는 시간대 제한 쿠폰을 지원하지 않습니다."))
                .andExpect(jsonPath("$.retryable").value(false));
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_UNSUPPORTED"));
    }

    @Test
    void 요청_오류_4xx는_FAILED_재시도하면_같은_키로_다시_보내_SYNCED() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        POS.mode.set(FakePosCoupons.Mode.BAD_REQUEST);
        syncService.runOnce(Instant.now());
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED")).andExpect(jsonPath("$.retryable").value(true));

        owner(post(retryUrl(c))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.posSyncStatus").value("PENDING"))
                .andExpect(jsonPath("$.executionStatus").value("PENDING"));
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_ALREADY_PENDING"));

        POS.mode.set(FakePosCoupons.Mode.OK);
        syncService.runOnce(Instant.now());

        assertThat(POS.postedKeys).containsExactly(c.key, c.key);            // 같은 실행 · 같은 키
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED"));
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_ALREADY_SYNCED"));
    }

    @Test
    void 시간_초과면_CHECKING_확인_전에는_다시_보내지_않고_조회로_SYNCED_정리() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        POS.mode.set(FakePosCoupons.Mode.SLOW_BUT_REGISTERED);               // POS 는 등록했지만 응답이 늦어 결과를 모른다
        Instant first = Instant.now();

        syncService.runOnce(first);

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("CHECKING"))
                .andExpect(jsonPath("$.executionStatus").value("CHECKING"))
                .andExpect(jsonPath("$.retryable").value(false));
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_CHECKING"));

        syncService.runOnce(first.plusSeconds(10));                          // 확인 간격(1분) 전: 조회도 다시 등록도 안 함
        assertThat(POS.posts.get()).isEqualTo(1);
        assertThat(POS.gets.get()).isZero();

        syncService.runOnce(first.plus(Duration.ofMinutes(2)));              // 같은 키로 조회 → 등록돼 있음
        assertThat(POS.posts.get()).isEqualTo(1);
        assertThat(POS.gets.get()).isEqualTo(1);
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.posCouponCode").value(POS.registered.get(c.key)));
    }

    @Test
    void POS_5xx면_CHECKING_조회해서_없으면_FAILED_재시도_가능() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        POS.mode.set(FakePosCoupons.Mode.DOWN);
        Instant first = Instant.now();

        syncService.runOnce(first);
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("CHECKING"));

        syncService.runOnce(first.plus(Duration.ofMinutes(2)));
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.message").value("POS 에 등록되지 않았어요. 다시 시도할 수 있어요"))
                .andExpect(jsonPath("$.retryable").value(true));
        assertThat(POS.posts.get()).isEqualTo(1);
    }

    @Test
    void 조회를_한도까지_해도_모르면_자동_확인을_멈추고_직접_확인_안내() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        POS.mode.set(FakePosCoupons.Mode.DOWN);
        POS.lookupDown.set(true);
        Instant t = Instant.now();
        syncService.runOnce(t);

        for (int i = 1; i <= 12; i++) {
            syncService.runOnce(t.plus(Duration.ofMinutes(2L * i)));
        }

        assertThat(POS.gets.get()).isEqualTo(10);                            // 최대 10번만 조회
        assertThat(POS.posts.get()).isEqualTo(1);                            // 다시 등록하지 않는다
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("CHECKING"))
                .andExpect(jsonPath("$.checkCount").value(10))
                .andExpect(jsonPath("$.manualCheckNeeded").value(true))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("POS 에서 이 쿠폰이 등록됐는지 직접 확인")))
                .andExpect(jsonPath("$.recheckable").value(true));

        // POS 가 살아났다 → 사장님 "다시 확인" (UF-20 4): 횟수를 0 으로 돌려 다음 회차에 다시 조회
        POS.lookupDown.set(false);
        POS.registered.put(c.key, "C-LATER");
        owner(post(checkUrl(c))).andExpect(status().isAccepted()).andExpect(jsonPath("$.checkCount").value(0))
                .andExpect(jsonPath("$.manualCheckNeeded").value(false));
        syncService.runOnce(t.plus(Duration.ofMinutes(30)));
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED")).andExpect(jsonPath("$.posCouponCode").value("C-LATER"));
        assertThat(POS.posts.get()).isEqualTo(1);
        owner(post(checkUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_NOT_CHECKING"));
    }

    @Test
    void 보내기_직전_조건이_바뀌었으면_보내지_않고_FAILED_대조_결과를_남기고_재시도는_409() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        jdbc.update("UPDATE menu SET sale_status = 'INACTIVE' WHERE menu_id = ?", latteId);   // 승인 뒤 대상 메뉴를 판매 중지

        syncService.runOnce(Instant.now());

        assertThat(POS.posts.get()).isZero();
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("승인한 뒤 조건이 바뀌어")));
        assertThat(jdbc.queryForObject("SELECT scope_check ->> 'valid' FROM execution WHERE idempotency_key = ?", String.class, c.key)).isEqualTo("false");
        assertThat(jdbc.queryForObject("SELECT scope_check -> 'issues' -> 0 ->> 'code' FROM execution WHERE idempotency_key = ?", String.class, c.key))
                .isEqualTo("UNKNOWN_MENU");
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_NOT_RETRYABLE"));
    }

    @Test
    void 보내기_직전_재검증은_자기_쿠폰을_빼고_보고_통과하면_대조_결과를_남긴다() throws Exception {
        // 예산 100,000 · 최대 부담 15,000 · 같은 메뉴 · 기간 · 시간대 — 자기 자신과 충돌하거나 예산을 두 번 세면 막힌다
        Coupon c = approvedCoupon(today(), today().plusDays(7));

        syncService.runOnce(Instant.now());

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED"));
        assertThat(jdbc.queryForObject("SELECT scope_check ->> 'valid' FROM execution WHERE idempotency_key = ?", String.class, c.key)).isEqualTo("true");
    }

    @Test
    void 이미_끝난_실행에는_결과를_반영하지_않는다() throws Exception {
        // 서버가 여러 대이거나 회차가 늦게 끝나도 잠근 뒤 지금 상태를 보고 건너뛴다 (#294 리뷰): 결과 반영 메서드를 직접 부른다
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        long id = jdbc.queryForObject("SELECT execution_id FROM execution WHERE idempotency_key = ?", Long.class, c.key);
        jdbc.update("UPDATE execution SET exec_status = 'SUCCEEDED', external_ref = 'C-DONE', resolved_at = now() WHERE execution_id = ?", id);
        Instant now = Instant.now();

        assertThat(approvalService.failExecution(id, "늦게 온 실패", now, true)).isFalse();
        assertThat(approvalService.markExecutionChecking(id, "늦게 온 결과 모름")).isFalse();
        assertThat(approvalService.succeedExecution(id, "C-LATE", now)).isFalse();
        assertThat(approvalService.recordExecutionCheck(id, now, "늦게 온 조회")).isFalse();
        assertThat(approvalService.recordScopeCheck(id, Map.of("valid", false))).isFalse();
        assertThat(exec(c, "exec_status")).isEqualTo("SUCCEEDED");
        assertThat(exec(c, "external_ref")).isEqualTo("C-DONE");
        assertThat(exec(c, "error_msg")).isNull();

        // 실패로 끝난 실행도 마찬가지: 늦게 온 성공이 덮지 않는다 (재시도로 PENDING 이 된 뒤에만 다시 보낸다)
        jdbc.update("UPDATE execution SET exec_status = 'FAILED', external_ref = NULL WHERE execution_id = ?", id);
        assertThat(approvalService.succeedExecution(id, "C-LATE", now)).isFalse();
        assertThat(exec(c, "exec_status")).isEqualTo("FAILED");

        // 진행 중(CHECKING)이면 반영한다
        jdbc.update("UPDATE execution SET exec_status = 'CHECKING' WHERE execution_id = ?", id);
        assertThat(approvalService.succeedExecution(id, "C-OK", now)).isTrue();
        assertThat(exec(c, "exec_status")).isEqualTo("SUCCEEDED");
        assertThat(exec(c, "external_ref")).isEqualTo("C-OK");
    }

    @Test
    void 서버가_POS_호출_중_멈춘_RUNNING은_조회로_정리한다() throws Exception {
        // 멈춘 실행 기준(15분)은 한 회차 최대 시간 · 작업 잠금(12분)보다 길다. 그보다 짧으면 아직 보내는 중일 수 있어 집지 않는다
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        jdbc.update("UPDATE execution SET exec_status = 'RUNNING', executed_at = now() - interval '20 minutes' WHERE idempotency_key = ?", c.key);
        POS.registered.put(c.key, "C-STUCK");                                // 멈추기 전에 POS 는 등록했다

        syncService.runOnce(Instant.now());

        assertThat(POS.posts.get()).isZero();
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED")).andExpect(jsonPath("$.posCouponCode").value("C-STUCK"));
    }

    @Test
    void 보내기_직전_운영_기간이_지났거나_POS_연동이_끊겼으면_보내지_않고_FAILED() throws Exception {
        Coupon expired = approvedCoupon(today().minusDays(10), today().minusDays(1));
        syncService.runOnce(Instant.now());
        owner(get(syncUrl(expired))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.message").value("운영 기간이 지나 POS 에 등록하지 않았어요. 새로 추천받아 주세요"))
                .andExpect(jsonPath("$.retryable").value(false));                // 다시 보내도 같은 결과
        owner(post(retryUrl(expired))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_NOT_RETRYABLE"));

        Coupon c = approvedCoupon(today(), today().plusDays(7));
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED' WHERE integration_id = ?", posId);
        syncService.runOnce(Instant.now());
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("POS 연동이 끊겨")))
                .andExpect(jsonPath("$.retryable").value(true));                 // 연동을 다시 잇고 재시도할 수 있다
        assertThat(POS.posts.get()).isZero();
        jdbc.update("UPDATE integration SET status = 'CONNECTED' WHERE integration_id = ?", posId);
        owner(post(retryUrl(c))).andExpect(status().isAccepted());
        syncService.runOnce(Instant.now());
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED"));
    }

    @Test
    void 다른_매장은_403_없는_쿠폰은_404() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        Long stranger = memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(get(syncUrl(c)).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))).andExpect(status().isForbidden());
        mvc.perform(post(retryUrl(c)).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))).andExpect(status().isForbidden());
        owner(get("/api/stores/" + storeId + "/coupons/999999999/pos-sync")).andExpect(status().isNotFound());
    }

    // ---- 도우미 ----

    /** 승인된 쿠폰 + POS 등록 실행(PENDING). 승인 API(#226)가 만드는 모양과 같다 */
    private record Coupon(long couponId, String key) {}

    private Coupon approvedCoupon(LocalDate from, LocalDate to) {
        String workflowKey = "coupon:store:" + storeId + ":" + UUID.randomUUID().toString().substring(0, 8);
        String name = "평일 오후 라떼 500원";
        Long suggestionId = jdbc.queryForObject("""
                INSERT INTO suggestion (store_id, workflow_key, version, change_source, suggestion_type, urgency_level, priority,
                                        title, payload, evidence, status, business_date)
                VALUES (?, ?, 1, 'AI_GENERATED', 'COUPON', 'NORMAL', 1, ?, '{}'::jsonb, '{}'::jsonb, 'APPROVED', current_date)
                RETURNING suggestion_id
                """, Long.class, storeId, workflowKey, name);
        Long approvalId = jdbc.queryForObject("""
                INSERT INTO approval (store_id, suggestion_id, decided_by_member_id, decision, decided_at)
                VALUES (?, ?, ?, 'APPROVED', now()) RETURNING approval_id
                """, Long.class, storeId, suggestionId, memberId);
        Map<String, Object> conditions = new LinkedHashMap<>();
        conditions.put("name", name);
        conditions.put("goal", "SLOW_HOURS");
        conditions.put("menuIds", List.of(latteId));
        conditions.put("discountType", "AMOUNT");
        conditions.put("discountValue", 500);
        conditions.put("validFrom", from.toString());
        conditions.put("validTo", to.toString());
        conditions.put("timeRanges", List.of(Map.of("start", "14:00", "end", "17:00")));
        conditions.put("daysOfWeek", List.of());
        conditions.put("issueQty", 30);
        conditions.put("usageLimitQty", null);
        conditions.put("reason", "한가한 오후 방문을 늘립니다");
        conditions.put("maxDiscountAmount", 15000);
        String conditionsJson = JSON.writeValueAsString(conditions);
        Long couponId = jdbc.queryForObject("""
                INSERT INTO coupon (store_id, approval_id, integration_id, name, conditions, valid_from, valid_to, issue_qty, pos_sync_status, workflow_key)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, 30, 'PENDING', ?) RETURNING coupon_id
                """, Long.class, storeId, approvalId, posId, name, conditionsJson, Date.valueOf(from), Date.valueOf(to), workflowKey);
        Map<String, Object> body = new LinkedHashMap<>(conditions);
        body.put("couponId", couponId);
        body.put("integrationId", posId);
        String key = "COUPON_CREATE:" + workflowKey;
        jdbc.update("""
                INSERT INTO execution (store_id, approval_id, coupon_id, operation, idempotency_key, exec_status, request_body)
                VALUES (?, ?, ?, 'COUPON_CREATE', ?, 'PENDING', ?::jsonb)
                """, storeId, approvalId, couponId, key, JSON.writeValueAsString(body));
        return new Coupon(couponId, key);
    }

    private String exec(Coupon c, String column) {
        return jdbc.queryForObject("SELECT " + column + " FROM execution WHERE idempotency_key = ?", String.class, c.key);
    }

    private String syncUrl(Coupon c) {
        return "/api/stores/" + storeId + "/coupons/" + c.couponId + "/pos-sync";
    }

    private String checkUrl(Coupon c) {
        return "/api/stores/" + storeId + "/coupons/" + c.couponId + "/sync-checks";
    }

    private String retryUrl(Coupon c) {
        return "/api/stores/" + storeId + "/coupons/" + c.couponId + "/sync-retries";
    }

    private static LocalDate today() {
        return LocalDate.now(KST);
    }

    private ResultActions owner(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
