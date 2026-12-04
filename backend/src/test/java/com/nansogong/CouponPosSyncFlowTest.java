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
import com.nansogong.dto.PosPluginCaller;
import com.nansogong.dto.PosPluginCouponCartRequest;
import com.nansogong.service.CouponPosPluginService;
import com.nansogong.service.CouponPosSyncService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.ZonedDateTime;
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
 * 승인한 쿠폰의 POS 반영 · 재시도 (구현-2-8 ②, #227) 와 토스 POS 플러그인 쿠폰 적용 · 사용 기록 (#393).
 * POS 반영 = 플러그인이 쿠폰 목록을 받아 감. 1분 작업 대신 CouponPosSyncService.runOnce(시각)를 직접 불러 회차를 진행한다 (테스트 설정에서 작업은 꺼져 있다).
 * 플러그인 키는 테스트마다 이 매장 연동에 새로 넣는다 (integration.plugin_key_hash = SHA-256).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class CouponPosSyncFlowTest {

    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private static final String LATTE_ITEM = "ITEM-LATTE";
    private static final String LATTE = "카페라떼";

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menus;
    @Autowired InventoryItemRepository items;
    @Autowired ItemCostRepository costs;
    @Autowired RecipeItemRepository recipes;
    @Autowired CouponPosSyncService syncService;
    @Autowired CouponPosPluginService pluginService;
    @Autowired com.nansogong.service.ApprovalService approvalService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, posId, latteId;
    String merchantId, key;

    @BeforeEach
    void setUp() {
        // 다른 테스트가 남긴 보낼 · 확인할 실행은 이 테스트 회차에서 빼 둔다 (회차는 DB 전체를 집는다)
        jdbc.update("UPDATE execution SET exec_status = 'MANUALLY_CLOSED' WHERE exec_status IN ('PENDING', 'RUNNING', 'CHECKING')");
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("s" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d8".formatted(memberId), "동기화카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        merchantId = String.valueOf(900_000_000L + Math.abs(UUID.randomUUID().getMostSignificantBits() % 100_000_000L));
        posId = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now()) RETURNING integration_id
                """, Long.class, storeId, merchantId);
        key = giveKey(posId);
        // 보내기 직전 재검증(승인 때와 같은 계산)을 통과하는 매장: 라떼 원가 950 → 1개 할인 상한 1,775, 운영 설정 저장
        latteId = menus.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        Instant since = Instant.parse("2020-01-01T00:00:00Z");
        Long milk = items.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        Long bean = items.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        costs.save(ItemCost.create(storeId, milk, new BigDecimal("2.5"), since, ItemCostSource.MANUAL, null));
        costs.save(ItemCost.create(storeId, bean, new BigDecimal("25"), since, ItemCostSource.MANUAL, null));
        recipes.save(RecipeItem.create(storeId, latteId, milk, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        recipes.save(RecipeItem.create(storeId, latteId, bean, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        // 토스 상품 "카페라떼" = 앱 메뉴 카페라떼 (POS 메뉴 연결. POS 메뉴 코드는 상품 이름, PosMenuClient.menuCode)
        jdbc.update("""
                INSERT INTO pos_menu_mapping (store_id, integration_id, pos_menu_code, pos_name, menu_id, status)
                VALUES (?, ?, ?, '카페라떼', ?, 'MAPPED')
                """, storeId, posId, LATTE, latteId);
        jdbc.update("UPDATE store SET coupon_settings = ?::jsonb WHERE store_id = ?",
                "{\"goal\":\"SLOW_HOURS\",\"monthlyBudget\":100000,\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":2}", storeId);
    }

    // ---- POS 반영: 보내기 직전 확인 → 플러그인 대기 → 플러그인이 받아 가면 SYNCED ----

    @Test
    void 확인을_통과하면_플러그인을_기다리고_플러그인이_받아_가면_SYNCED() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));

        syncService.runOnce(Instant.now());

        owner(get(syncUrl(c))).andExpect(status().isOk())
                .andExpect(jsonPath("$.posSyncStatus").value("PENDING"))
                .andExpect(jsonPath("$.executionStatus").value("CHECKING"))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("플러그인이 쿠폰을 받아 가면")))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.posCouponCode").doesNotExist());
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_CHECKING"));
        assertThat(jdbc.queryForObject("SELECT scope_check ->> 'valid' FROM execution WHERE idempotency_key = ?", String.class, c.key)).isEqualTo("true");

        syncService.runOnce(Instant.now().plusSeconds(3600));                 // POS 가 꺼져 있으면 몇 시간이고 기다린다 (실패 · 직접 확인으로 바꾸지 않는다)
        assertThat(exec(c, "exec_status")).isEqualTo("CHECKING");

        plugin("/applicable", cart(latte(1, 4500))).andExpect(status().isOk());

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED"))
                .andExpect(jsonPath("$.posCouponCode").value("NSG-" + c.couponId))
                .andExpect(jsonPath("$.executionStatus").value("SUCCEEDED"))
                .andExpect(jsonPath("$.posSyncedAt").isNotEmpty());
        assertThat(exec(c, "external_ref")).isEqualTo("NSG-" + c.couponId);
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_ALREADY_SYNCED"));
    }

    @Test
    void 확인_전인_쿠폰은_플러그인이_받아_가도_반영하지_않는다() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));                // 작업이 아직 확인하지 않음 (PENDING)

        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(0));

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("PENDING")).andExpect(jsonPath("$.executionStatus").value("PENDING"));
    }

    @Test
    void 보내기_직전_조건이_바뀌었으면_FAILED_대조_결과를_남기고_재시도는_409() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        jdbc.update("UPDATE menu SET sale_status = 'INACTIVE' WHERE menu_id = ?", latteId);   // 승인 뒤 대상 메뉴를 판매 중지

        syncService.runOnce(Instant.now());

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("승인한 뒤 조건이 바뀌어")));
        assertThat(jdbc.queryForObject("SELECT scope_check ->> 'valid' FROM execution WHERE idempotency_key = ?", String.class, c.key)).isEqualTo("false");
        assertThat(jdbc.queryForObject("SELECT scope_check -> 'issues' -> 0 ->> 'code' FROM execution WHERE idempotency_key = ?", String.class, c.key))
                .isEqualTo("UNKNOWN_MENU");
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_NOT_RETRYABLE"));
    }

    @Test
    void 보내기_직전_운영_기간이_지났거나_POS_연동이_끊겼으면_FAILED() throws Exception {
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
        jdbc.update("UPDATE integration SET status = 'CONNECTED' WHERE integration_id = ?", posId);
        owner(post(retryUrl(c))).andExpect(status().isAccepted())
                .andExpect(jsonPath("$.posSyncStatus").value("PENDING")).andExpect(jsonPath("$.executionStatus").value("PENDING"));
        owner(post(retryUrl(c))).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_POS_ALREADY_PENDING"));
        syncService.runOnce(Instant.now());
        plugin("/applicable", cart(latte(1, 4500)));
        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("SYNCED"));
    }

    @Test
    void 확인_중_서버가_멈춘_RUNNING은_다시_시도할_수_있는_실패로_정리한다() throws Exception {
        // 멈춘 실행 기준(15분)은 작업 잠금(12분)보다 길다. 그보다 짧으면 아직 확인 중일 수 있어 집지 않는다
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        jdbc.update("UPDATE execution SET exec_status = 'RUNNING', executed_at = now() - interval '5 minutes' WHERE idempotency_key = ?", c.key);
        syncService.runOnce(Instant.now());
        assertThat(exec(c, "exec_status")).isEqualTo("RUNNING");

        jdbc.update("UPDATE execution SET executed_at = now() - interval '20 minutes' WHERE idempotency_key = ?", c.key);
        syncService.runOnce(Instant.now());

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED")).andExpect(jsonPath("$.retryable").value(true));
        owner(post(retryUrl(c))).andExpect(status().isAccepted());
        syncService.runOnce(Instant.now());
        assertThat(exec(c, "exec_status")).isEqualTo("CHECKING");
    }

    @Test
    void 플러그인을_기다리는_사이_운영_기간이_지나면_다시_보낼_수_없는_실패() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(1));
        syncService.runOnce(Instant.now());
        assertThat(exec(c, "exec_status")).isEqualTo("CHECKING");

        syncService.runOnce(Instant.now().plus(java.time.Duration.ofDays(3)));   // POS 가 꺼진 채 기간이 지남

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.executionStatus").value("FAILED"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("운영 기간이 지났어요")));
    }

    @Test
    void 받아_갈_때_조건이_바뀌었으면_SYNCED_대신_실패() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        syncService.runOnce(Instant.now());
        assertThat(exec(c, "exec_status")).isEqualTo("CHECKING");
        jdbc.update("UPDATE menu SET sale_status = 'INACTIVE' WHERE menu_id = ?", latteId);   // POS 가 꺼져 있던 사이 판매 중지

        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(0));

        owner(get(syncUrl(c))).andExpect(jsonPath("$.posSyncStatus").value("FAILED"))
                .andExpect(jsonPath("$.retryable").value(false))
                .andExpect(jsonPath("$.message").value(org.hamcrest.Matchers.containsString("승인한 뒤 조건이 바뀌어")));
    }

    @Test
    void 다른_연동의_플러그인이_받아_가도_반영하지_않는다() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));               // 연동 posId 의 쿠폰
        syncService.runOnce(Instant.now());
        String otherMerchant = String.valueOf(Long.parseLong(merchantId) + 1);
        Long otherPos = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now()) RETURNING integration_id
                """, Long.class, storeId, otherMerchant);
        String otherKey = giveKey(otherPos);

        mvc.perform(post("/api/pos-plugin/coupons/applicable").header("X-Plugin-Key", otherKey).contentType("application/json")
                .content(cart(latte(1, 4500)).replace(merchantId, otherMerchant))).andExpect(status().isOk());

        assertThat(exec(c, "exec_status")).isEqualTo("CHECKING");
        plugin("/applicable", cart(latte(1, 4500))).andExpect(status().isOk());
        assertThat(exec(c, "exec_status")).isEqualTo("SUCCEEDED");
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
        assertThat(approvalService.recordScopeCheck(id, Map.of("valid", false))).isFalse();
        assertThat(exec(c, "exec_status")).isEqualTo("SUCCEEDED");
        assertThat(exec(c, "external_ref")).isEqualTo("C-DONE");
        assertThat(exec(c, "error_msg")).isNull();

        // 실패로 끝난 실행도 마찬가지: 늦게 온 성공이 덮지 않는다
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
    void 다른_매장은_403_없는_쿠폰은_404() throws Exception {
        Coupon c = approvedCoupon(today(), today().plusDays(7));
        Long stranger = memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0001")).getId();
        mvc.perform(get(syncUrl(c)).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))).andExpect(status().isForbidden());
        mvc.perform(post(retryUrl(c)).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))).andExpect(status().isForbidden());
        owner(get("/api/stores/" + storeId + "/coupons/999999999/pos-sync")).andExpect(status().isNotFound());
    }

    // ---- POS 플러그인 (#393) ----

    @Test
    void 플러그인_키가_없거나_틀리거나_해제한_연동이면_401_다른_매장_키는_403_사용자_토큰으로는_못_들어온다() throws Exception {
        String body = cart(latte(1, 4500));
        mvc.perform(post("/api/pos-plugin/coupons/applicable").contentType("application/json").content(body))
                .andExpect(status().isUnauthorized()).andExpect(jsonPath("$.code").value("INVALID_PLUGIN_KEY"));
        mvc.perform(post("/api/pos-plugin/coupons/applicable").header("X-Plugin-Key", "wrong").contentType("application/json").content(body))
                .andExpect(status().isUnauthorized());
        mvc.perform(post("/api/pos-plugin/coupons/applicable").with(jwt().jwt(j -> j.subject(String.valueOf(memberId))))
                .contentType("application/json").content(body)).andExpect(status().isUnauthorized());

        // 이 매장 키로 다른 가맹점 행세 → 403
        plugin("/applicable", body.replace(merchantId, "123"))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("PLUGIN_KEY_MISMATCH"));
        plugin("/applicable", "{\"merchantId\":\"\",\"lines\":[]}").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        jdbc.update("UPDATE integration SET status = 'DISCONNECTED' WHERE integration_id = ?", posId);
        plugin("/applicable", body).andExpect(status().isUnauthorized());
    }

    @Test
    void 사장님이_플러그인_키를_발급하면_전_키는_못_쓰고_해제하면_키가_사라진다() throws Exception {
        String issued = JSON.readTree(owner(post(pluginKeyUrl())).andExpect(status().isCreated())
                .andExpect(jsonPath("$.integrationId").value(posId))
                .andReturn().getResponse().getContentAsString()).path("pluginKey").asString();
        assertThat(issued).startsWith("nsg_").hasSizeGreaterThan(40);
        assertThat(jdbc.queryForObject("SELECT plugin_key_hash FROM integration WHERE integration_id = ?", String.class, posId))
                .hasSize(64).isNotEqualTo(issued);                              // 원문은 저장하지 않는다

        plugin("/applicable", cart(latte(1, 4500))).andExpect(status().isUnauthorized());   // 전 키
        key = issued;
        plugin("/applicable", cart(latte(1, 4500))).andExpect(status().isOk());
        owner(get("/api/stores/" + storeId + "/integrations?provider=TOSS_PLACE"))
                .andExpect(jsonPath("$[0].pluginKeyIssuedAt").isNotEmpty())
                .andExpect(jsonPath("$[0].pluginKey").doesNotExist());

        Long stranger = memberRepository.save(Member.create("k" + UUID.randomUUID().toString().substring(0, 20), "hash", "남", "010-0000-0002")).getId();
        mvc.perform(post(pluginKeyUrl()).with(jwt().jwt(j -> j.subject(String.valueOf(stranger))))).andExpect(status().isForbidden());

        owner(post("/api/stores/" + storeId + "/integrations/" + posId + "/disconnect")).andExpect(status().isOk());
        plugin("/applicable", cart(latte(1, 4500))).andExpect(status().isUnauthorized());
        owner(post(pluginKeyUrl())).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("INTEGRATION_NOT_CONNECTED"));
    }

    @Test
    void 장바구니의_대상_메뉴_1개에_할인하고_한_번_더_감싼_JSON도_받는다() throws Exception {
        Coupon c = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 500, List.of(), List.of(), 30);
        String body = cart(latte(2, 4500), line("ITEM-COOKIE", "쿠키", 1, 3000));

        plugin("/applicable", body).andExpect(status().isOk())
                .andExpect(jsonPath("$.coupons.length()").value(1))
                .andExpect(jsonPath("$.coupons[0].couponId").value(c.couponId))
                .andExpect(jsonPath("$.coupons[0].code").value("NSG-" + c.couponId))
                .andExpect(jsonPath("$.coupons[0].discountAmount").value(500))          // 2잔이어도 쿠폰 1번 = 1잔 할인
                .andExpect(jsonPath("$.coupons[0].itemId").value(LATTE_ITEM))
                .andExpect(jsonPath("$.coupons[0].discountTitle").value("[난소공] 평일 오후 라떼 500원"));

        // 플러그인 http.post 가 문자열 본문을 JSON 문자열로 한 번 더 감싸 보낸 경우
        plugin("/applicable", JSON.writeValueAsString(body)).andExpect(jsonPath("$.coupons[0].discountAmount").value(500));

        plugin("/applicable", cart(line("ITEM-COOKIE", "쿠키", 1, 3000))).andExpect(jsonPath("$.coupons.length()").value(0));
    }

    @Test
    void 정률은_앱_판매가_기준이고_POS_가격을_넘지_않는다() throws Exception {
        syncedCoupon(today(), today().plusDays(7), "RATE", 13, List.of(), List.of(), 30);
        plugin("/applicable", cart(latte(1, 5000)))                     // POS 가 더 비싸도 앱 판매가 4,500 × 13% = 585
                .andExpect(jsonPath("$.coupons[0].discountAmount").value(585));
        plugin("/applicable", cart(latte(1, 4000)))                     // POS 가 더 싸면 POS 가격 4,000 × 13% = 520
                .andExpect(jsonPath("$.coupons[0].discountAmount").value(520));
    }

    @Test
    void 요일_시간대_밖이면_쓸_수_없다() {
        LocalDate monday = today().with(java.time.temporal.TemporalAdjusters.nextOrSame(java.time.DayOfWeek.MONDAY));
        syncedCoupon(today(), monday.plusDays(7), "AMOUNT", 500, List.of(Map.of("start", "14:00", "end", "17:00")), List.of("MON"), 30);
        PosPluginCouponCartRequest request = new PosPluginCouponCartRequest(merchantId, List.of(new PosPluginCouponCartRequest.Line(LATTE_ITEM, LATTE, 1, 4500L)), null);
        PosPluginCaller caller = caller();

        assertThat(pluginService.applicable(caller, request, kst(monday, 14, 0)).coupons()).hasSize(1);
        assertThat(pluginService.applicable(caller, request, kst(monday, 16, 59)).coupons()).hasSize(1);
        assertThat(pluginService.applicable(caller, request, kst(monday, 17, 0)).coupons()).isEmpty();    // 끝 시각은 빼고
        assertThat(pluginService.applicable(caller, request, kst(monday, 13, 59)).coupons()).isEmpty();
        assertThat(pluginService.applicable(caller, request, kst(monday.plusDays(1), 15, 0)).coupons()).isEmpty();   // 화요일
    }

    @Test
    void 확정은_한도를_잡고_사용은_잡은_할인액으로_주문마다_한_번만_기록하고_한도를_다_쓰면_더_안_나온다() throws Exception {
        Coupon c = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 500, List.of(), List.of(), 1);   // 발행 1장
        String applyBody = cartWithCoupon(c.couponId, latte(1, 4500));

        long hold = holdOf(plugin("/apply", applyBody).andExpect(status().isOk()).andExpect(jsonPath("$.discountAmount").value(500)));
        plugin("/apply", cartWithCoupon(999_999_999L, latte(1, 4500)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_NOT_APPLICABLE"));
        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(0));   // 1장이 잡혀 있다
        plugin("/apply", applyBody).andExpect(status().isConflict());

        String use = useBody(c.couponId, hold, "ORDER-1", 4000);
        plugin("/use", use).andExpect(status().isOk()).andExpect(jsonPath("$.recorded").value(true));
        plugin("/use", use).andExpect(status().isOk()).andExpect(jsonPath("$.recorded").value(false));   // 같은 주문은 한 번
        plugin("/use", useBody(c.couponId, hold, "ORDER-1", 3900))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_EVENT_CONFLICT"));
        plugin("/use", useBody(c.couponId, hold, "ORDER-2", 4000))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_ALREADY_USED"));
        plugin("/release", releaseBody(hold)).andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_ALREADY_USED"));
        assertThat(jdbc.queryForObject("""
                SELECT count(*) FROM coupon_redemption WHERE coupon_id = ? AND event_type = 'USE' AND external_event_id = 'plugin-order:ORDER-1'
                  AND pos_coupon_code = ? AND discount_amount = 500 AND order_amount = 4000 AND integration_id = ? AND store_id = ?
                """, Long.class, c.couponId, "NSG-" + c.couponId, posId, storeId)).isEqualTo(1);

        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(0));   // 1장 다 씀
        plugin("/apply", applyBody).andExpect(status().isConflict());

        // 쿠폰 성과: 판매 주문 연결 전에도 플러그인 사용은 1건으로 센다. 토스 주문 ID 는 응답에 넣지 않는다
        String range = "?from=" + today() + "&to=" + today().plusDays(1);
        owner(get("/api/stores/" + storeId + "/coupons/" + c.couponId + "/performance" + range)).andExpect(status().isOk())
                .andExpect(jsonPath("$.item.usage.useCount").value(1))
                .andExpect(jsonPath("$.item.usage.discountAmount").value(500))
                .andExpect(jsonPath("$.item.usage.appliedSales").value(4000))
                .andExpect(jsonPath("$.item.usage.missingReasons", org.hamcrest.Matchers.not(org.hamcrest.Matchers.hasItem("ORDER_LINK_MISSING"))));
        owner(get("/api/stores/" + storeId + "/coupons/" + c.couponId + "/redemptions" + range)).andExpect(status().isOk())
                .andExpect(jsonPath("$.events.content[0].pluginOrder").doesNotExist());
    }

    @Test
    void 같은_주문에_다른_쿠폰_사용이_오면_기존_기록은_두고_안_쓴_예약을_푼다() throws Exception {
        Coupon first = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 500, List.of(), List.of(), 5);
        Coupon second = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 300, List.of(), List.of(), 5);
        long firstHold = holdOf(plugin("/apply", cartWithCoupon(first.couponId, latte(1, 4500))).andExpect(status().isOk()));
        long secondHold = holdOf(plugin("/apply", cartWithCoupon(second.couponId, latte(1, 4500))).andExpect(status().isOk()));
        plugin("/use", useBody(first.couponId, firstHold, "ORDER-1", 4000)).andExpect(status().isOk());

        plugin("/use", useBody(second.couponId, secondHold, "ORDER-1", 4200))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("COUPON_EVENT_CONFLICT"));
        assertThat(jdbc.queryForObject("SELECT released_at IS NOT NULL FROM coupon_apply_hold WHERE coupon_apply_hold_id = ?",
                Boolean.class, secondHold)).isTrue();
        plugin("/use", useBody(second.couponId, secondHold, "ORDER-2", 4200))      // 버린 예약을 다른 주문에 쓰지 못한다
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_RELEASED"));
        assertThat(jdbc.queryForList("SELECT coupon_id FROM coupon_redemption WHERE external_event_id = 'plugin-order:ORDER-1' AND coupon_id IN (?, ?)",
                Long.class, first.couponId, second.couponId)).containsExactly(first.couponId);
    }

    @Test
    void 한도_1장_쿠폰을_동시에_적용하면_하나만_된다() throws Exception {
        Coupon c = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 500, List.of(), List.of(), 1);
        PosPluginCouponCartRequest request = new PosPluginCouponCartRequest(merchantId,
                List.of(new PosPluginCouponCartRequest.Line(LATTE_ITEM, LATTE, 1, 4500L)), c.couponId);
        PosPluginCaller caller = caller();
        java.util.concurrent.CyclicBarrier start = new java.util.concurrent.CyclicBarrier(2);
        java.util.concurrent.ExecutorService pool = java.util.concurrent.Executors.newFixedThreadPool(2);
        try {
            List<java.util.concurrent.Future<String>> results = pool.invokeAll(List.of(() -> tryApply(start, caller, request), () -> tryApply(start, caller, request)));
            List<String> outcomes = new java.util.ArrayList<>();
            for (var r : results) outcomes.add(r.get());
            assertThat(outcomes).containsExactlyInAnyOrder("OK", "COUPON_NOT_APPLICABLE");
        } finally {
            pool.shutdownNow();
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon_apply_hold WHERE coupon_id = ?", Long.class, c.couponId)).isEqualTo(1);
    }

    @Test
    void 주문을_못_만들어_풀거나_시간이_지나면_한도가_돌아온다() throws Exception {
        Coupon c = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 500, List.of(), List.of(), 1);
        String applyBody = cartWithCoupon(c.couponId, latte(1, 4500));

        long hold = holdOf(plugin("/apply", applyBody).andExpect(status().isOk()));
        plugin("/release", releaseBody(hold)).andExpect(status().isNoContent());
        plugin("/release", releaseBody(hold)).andExpect(status().isNoContent());   // 다시 보내도 같다
        plugin("/use", useBody(c.couponId, hold, "ORDER-R", 4000))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("HOLD_RELEASED"));
        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(1));

        // 아무것도 안 오면 5분 뒤 풀린다. 그 뒤 온 사용도 주문이 있으니 잡은 할인액으로 기록한다
        PosPluginCouponCartRequest request = new PosPluginCouponCartRequest(merchantId,
                List.of(new PosPluginCouponCartRequest.Line(LATTE_ITEM, LATTE, 1, 4500L)), null);
        Instant now = Instant.now();
        long late = holdOf(plugin("/apply", applyBody).andExpect(status().isOk()));
        assertThat(pluginService.applicable(caller(), request, now.plusSeconds(60)).coupons()).isEmpty();
        assertThat(pluginService.applicable(caller(), request, now.plusSeconds(6 * 60)).coupons()).hasSize(1);
        plugin("/use", useBody(c.couponId, late, "ORDER-L", 4000)).andExpect(jsonPath("$.recorded").value(true));
    }

    @Test
    void 할인액_전체를_되돌린_취소만_한도를_돌려준다() throws Exception {
        Coupon c = syncedCoupon(today(), today().plusDays(7), "AMOUNT", 500, List.of(), List.of(), 1);
        long hold = holdOf(plugin("/apply", cartWithCoupon(c.couponId, latte(1, 4500))));
        plugin("/use", useBody(c.couponId, hold, "ORDER-C", 4000)).andExpect(jsonPath("$.recorded").value(true));
        long useId = jdbc.queryForObject("SELECT coupon_redemption_id FROM coupon_redemption WHERE external_event_id = 'plugin-order:ORDER-C'", Long.class);

        cancel(c, useId, "CANCEL", "CANCEL-PART", -100);                      // 금액이 다른 취소: 의미를 정하지 않아 한도를 돌려주지 않는다
        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(0));

        jdbc.update("DELETE FROM coupon_redemption WHERE external_event_id = 'CANCEL-PART'");
        cancel(c, useId, "CANCEL", "CANCEL-FULL", -500);                      // 할인액 전체를 되돌림
        cancel(c, useId, "CANCEL", "CANCEL-FULL-2", -500);                    // 같은 취소가 다른 번호로 또 와도 한 번만
        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(1));

        cancel(c, useId, "REFUND", "REFUND-1", -200);                         // 환불이 겹치면 확실하지 않다
        plugin("/applicable", cart(latte(1, 4500))).andExpect(jsonPath("$.coupons.length()").value(0));
    }

    @Test
    void 예약_없이는_사용을_기록하지_않는다() throws Exception {
        Coupon pending = approvedCoupon(today(), today().plusDays(7));
        plugin("/use", useBody(pending.couponId, 999_999_999L, "ORDER-P", 4000))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("HOLD_NOT_FOUND"));
        plugin("/use", useBody(999_999_999L, 999_999_999L, "ORDER-X", 4000))
                .andExpect(status().isNotFound()).andExpect(jsonPath("$.code").value("COUPON_NOT_FOUND"));
        plugin("/release", releaseBody(999_999_999L)).andExpect(status().isNotFound());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon_redemption WHERE store_id = ?", Long.class, storeId)).isZero();
    }

    // ---- 도우미 ----

    /** 승인된 쿠폰 + POS 반영 실행(PENDING). 승인 API(#226)가 만드는 모양과 같다 */
    private record Coupon(long couponId, String key) {}

    private Coupon approvedCoupon(LocalDate from, LocalDate to) {
        return approvedCoupon(from, to, "AMOUNT", 500, List.of(), List.of(), 30);
    }

    /** 승인 → 확인 통과 → 플러그인이 받아 감까지 마친 쿠폰 (SYNCED) */
    private Coupon syncedCoupon(LocalDate from, LocalDate to, String type, int value, List<Map<String, String>> times, List<String> days, int issueQty) {
        Coupon c = approvedCoupon(from, to, type, value, times, days, issueQty);
        jdbc.update("UPDATE execution SET exec_status = 'SUCCEEDED', external_ref = ? WHERE idempotency_key = ?", "NSG-" + c.couponId, c.key);
        jdbc.update("UPDATE coupon SET pos_sync_status = 'SYNCED', pos_coupon_code = ?, pos_synced_at = now() WHERE coupon_id = ?", "NSG-" + c.couponId, c.couponId);
        return c;
    }

    private Coupon approvedCoupon(LocalDate from, LocalDate to, String type, int value, List<Map<String, String>> times, List<String> days, int issueQty) {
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
        conditions.put("discountType", type);
        conditions.put("discountValue", value);
        conditions.put("validFrom", from.toString());
        conditions.put("validTo", to.toString());
        conditions.put("timeRanges", times);
        conditions.put("daysOfWeek", days);
        conditions.put("issueQty", issueQty);
        conditions.put("usageLimitQty", null);
        conditions.put("reason", "한가한 오후 방문을 늘립니다");
        conditions.put("maxDiscountAmount", 15000);
        String conditionsJson = JSON.writeValueAsString(conditions);
        Long couponId = jdbc.queryForObject("""
                INSERT INTO coupon (store_id, approval_id, integration_id, name, conditions, valid_from, valid_to, issue_qty, pos_sync_status, workflow_key)
                VALUES (?, ?, ?, ?, ?::jsonb, ?, ?, ?, 'PENDING', ?) RETURNING coupon_id
                """, Long.class, storeId, approvalId, posId, name, conditionsJson, Date.valueOf(from), Date.valueOf(to), issueQty, workflowKey);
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

    private String retryUrl(Coupon c) {
        return "/api/stores/" + storeId + "/coupons/" + c.couponId + "/sync-retries";
    }

    private ResultActions plugin(String path, String body) throws Exception {
        return mvc.perform(post("/api/pos-plugin/coupons" + path).header("X-Plugin-Key", key).contentType("application/json").content(body));
    }

    /** 연동에 플러그인 키를 넣는다 (발급 API 와 같은 SHA-256 16진수) */
    private String giveKey(Long integrationId) {
        String k = "nsg_test_" + UUID.randomUUID();
        jdbc.update("UPDATE integration SET plugin_key_hash = encode(sha256(convert_to(?, 'UTF8')), 'hex'), plugin_key_issued_at = now() WHERE integration_id = ?",
                k, integrationId);
        return k;
    }

    private PosPluginCaller caller() {
        return new PosPluginCaller(storeId, posId, merchantId);
    }

    private String pluginKeyUrl() {
        return "/api/stores/" + storeId + "/integrations/" + posId + "/plugin-key";
    }

    private static long holdOf(ResultActions apply) throws Exception {
        return JSON.readTree(apply.andReturn().getResponse().getContentAsString()).path("holdId").asLong();
    }

    private String tryApply(java.util.concurrent.CyclicBarrier start, PosPluginCaller caller, PosPluginCouponCartRequest request) throws Exception {
        start.await();
        try {
            pluginService.apply(caller, request, Instant.now());
            return "OK";
        } catch (com.nansogong.exception.CouponException e) {
            return e.getCode();
        }
    }

    private void cancel(Coupon c, long useId, String type, String eventId, int discount) {
        jdbc.update("""
                INSERT INTO coupon_redemption (store_id, integration_id, external_event_id, pos_coupon_code, coupon_id, event_type,
                                               discount_amount, occurred_at, received_at, original_coupon_redemption_id)
                VALUES (?, ?, ?, ?, ?, ?, ?, now(), now(), ?)
                """, storeId, posId, eventId, "NSG-" + c.couponId, c.couponId, type, discount, useId);
    }

    private static Map<String, Object> line(String itemId, String title, int quantity, long unitPrice) {
        return Map.of("itemId", itemId, "title", title, "quantity", quantity, "unitPrice", unitPrice);
    }

    private static Map<String, Object> latte(int quantity, long unitPrice) {
        return line(LATTE_ITEM, LATTE, quantity, unitPrice);
    }

    @SafeVarargs
    private String cart(Map<String, Object>... lines) {
        return JSON.writeValueAsString(Map.of("merchantId", merchantId, "lines", List.of(lines)));
    }

    @SafeVarargs
    private String cartWithCoupon(long couponId, Map<String, Object>... lines) {
        return JSON.writeValueAsString(Map.of("merchantId", merchantId, "lines", List.of(lines), "couponId", couponId));
    }

    private String useBody(long couponId, long holdId, String orderId, long orderAmount) {
        return JSON.writeValueAsString(Map.of("merchantId", merchantId, "couponId", couponId, "holdId", holdId, "orderId", orderId,
                "orderAmount", orderAmount));
    }

    private String releaseBody(long holdId) {
        return JSON.writeValueAsString(Map.of("merchantId", merchantId, "holdId", holdId));
    }

    private static Instant kst(LocalDate date, int hour, int minute) {
        return ZonedDateTime.of(date.atTime(hour, minute), KST).toInstant();
    }

    private static LocalDate today() {
        return LocalDate.now(KST);
    }

    private ResultActions owner(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }
}
