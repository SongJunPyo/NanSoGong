package com.nansogong;

import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobType;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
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
import com.nansogong.model.Suggestion;
import com.nansogong.model.SuggestionType;
import com.nansogong.dto.PosPluginCaller;
import com.nansogong.dto.PosPluginCouponCartRequest;
import com.nansogong.dto.PosPluginCouponReleaseRequest;
import com.nansogong.dto.PosPluginCouponUseRequest;
import com.nansogong.exception.CouponException;
import com.nansogong.repository.AgentJobRepository;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.ItemCostRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.RecipeItemRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.repository.SuggestionRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.ArrayList;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 쿠폰 추천안 승인 · 보류 · 반려 (#226): 승인하면 현재 조건으로 다시 검증하고 approval · coupon(PENDING) · execution(COUPON_CREATE) 을 만든다.
 * 같은 결정은 한 번만 반영, 최신 버전의 검토 대기 · 보류만 결정, POS 연동이 없으면 승인 409.
 */
@SpringBootTest(properties = "app.inventory.deduct-job-enabled=false")
@Import(TestcontainersConfig.class)
class CouponManageFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired MenuRepository menus;
    @Autowired InventoryItemRepository items;
    @Autowired ItemCostRepository costs;
    @Autowired RecipeItemRepository recipes;
    @Autowired InventoryStockCountRepository stockCounts;
    @Autowired SuggestionRepository suggestions;
    @Autowired AgentJobRepository jobs;
    @Autowired JdbcTemplate jdbc;
    @Autowired com.nansogong.service.CouponPosPluginService plugin;

    MockMvc mvc;
    Long memberId, storeId, latteId, posId;
    LocalDate from;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = members.save(Member.create("e" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "01000000000")).getId();
        storeId = stores.save(Store.create(memberId, "%09d1".formatted(memberId), "승인카페", "사장", LocalDate.of(2020, 1, 1))).getId();
        latteId = menus.save(Menu.create(storeId, "카페라떼", "커피", new BigDecimal("4500"), MenuSource.POS)).getId();
        // 라떼 원가 950 → 1개 할인 상한 (4500 − 950) × 50% = 1,775
        Instant since = Instant.parse("2020-01-01T00:00:00Z");
        Long milk = items.save(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, null, ItemUnit.ML, null, null)).getId();
        Long bean = items.save(InventoryItem.create(storeId, "원두", ItemType.INGREDIENT, null, ItemUnit.G, null, null)).getId();
        costs.save(ItemCost.create(storeId, milk, new BigDecimal("2.5"), since, ItemCostSource.MANUAL, null));
        costs.save(ItemCost.create(storeId, bean, new BigDecimal("25"), since, ItemCostSource.MANUAL, null));
        recipes.save(RecipeItem.create(storeId, latteId, milk, new BigDecimal("200"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        recipes.save(RecipeItem.create(storeId, latteId, bean, new BigDecimal("18"), RecipeAppliesTo.ALL, RecipeSource.OWNER, since));
        jdbc.update("UPDATE store SET coupon_settings = ?::jsonb WHERE store_id = ?",
                "{\"goal\":\"SLOW_HOURS\",\"monthlyBudget\":100000,\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":2}", storeId);
        from = LocalDate.now(KST).plusDays(2);
        posId = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now()) RETURNING integration_id
                """, Long.class, storeId, "TP-" + UUID.randomUUID());
    }


    @Test
    void 수정은_새버전과_승인을_만들고_원조건과_사용기록을_보존하며_재전송은_한번만_반영한다() throws Exception {
        long old = original();
        String before = jdbc.queryForObject("SELECT conditions::text FROM coupon WHERE coupon_id=?", String.class, old);
        jdbc.update("UPDATE coupon SET pos_coupon_code=?, pos_sync_status='SYNCED' WHERE coupon_id=?", "NSG-"+old, old);
        jdbc.update("INSERT INTO coupon_redemption(store_id,integration_id,external_event_id,pos_coupon_code,coupon_id,event_type,discount_amount,order_amount,occurred_at,received_at) VALUES (?,?,?,?,?,'USE',500,4500,now(),now())", storeId,posId,"manage-use-"+old,"NSG-"+old,old);
        String result = revise(old,"request-1",condition(from,"700")).andExpect(status().isCreated()).andExpect(jsonPath("coupon.revision").value(2)).andReturn().getResponse().getContentAsString();
        long next=JSON.readTree(result).path("coupon").path("couponId").asLong();
        assertThat(next).isNotEqualTo(old);
        assertThat(jdbc.queryForObject("SELECT management_status FROM coupon WHERE coupon_id=?",String.class,old)).isEqualTo("REPLACED");
        assertThat(jdbc.queryForObject("SELECT conditions::text FROM coupon WHERE coupon_id=?",String.class,old)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon_redemption WHERE coupon_id=?",Integer.class,old)).isEqualTo(1);
        revise(old,"request-1",condition(from,"700")).andExpect(status().isOk()).andExpect(jsonPath("coupon.couponId").value(next));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon WHERE store_id=?",Integer.class,storeId)).isEqualTo(2);
        revise(old,"request-1",condition(from,"800")).andExpect(status().isConflict());
        mvc.perform(get(base(next)+"/management").with(jwt().jwt(j -> j.subject(memberId.toString())))).andExpect(status().isOk()).andExpect(jsonPath("history.length()").value(2));
    }

    @Test
    void 취소는_반복해도_승인하나만_추가하고_POS적용대상에서_제외하며_이력을_남긴다() throws Exception {
        long id=original();
        jdbc.update("UPDATE coupon SET pos_coupon_code=?,pos_sync_status='SYNCED' WHERE coupon_id=?","NSG-"+id,id);
        jdbc.update("INSERT INTO pos_menu_mapping(store_id,integration_id,pos_menu_code,pos_name,menu_id,status) VALUES (?,?,?,'카페라떼',?,'MAPPED')",storeId,posId,com.nansogong.service.PosMenuClient.menuCode("카페라떼"),latteId);
        String merchant=jdbc.queryForObject("SELECT external_store_id FROM integration WHERE integration_id=?",String.class,posId);
        var caller=new com.nansogong.dto.PosPluginCaller(storeId,posId,merchant);
        var cart=new com.nansogong.dto.PosPluginCouponCartRequest(merchant,List.of(new com.nansogong.dto.PosPluginCouponCartRequest.Line("latte","카페라떼",1,4500L)),id);
        Instant at=from.atTime(15,0).atZone(KST).toInstant();
        var held=plugin.apply(caller,cart,at);
        cancel(id).andExpect(status().isOk()).andExpect(jsonPath("managementStatus").value("STOPPED"));
        cancel(id).andExpect(status().isOk());
        org.assertj.core.api.Assertions.assertThatThrownBy(() -> plugin.apply(caller,cart,at)).isInstanceOf(com.nansogong.exception.CouponException.class);
        plugin.use(caller,new com.nansogong.dto.PosPluginCouponUseRequest(merchant,id,held.holdId(),"before-stop",new BigDecimal("4000")),at);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon_redemption WHERE coupon_id=?",Integer.class,id)).isEqualTo(1);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE store_id=?",Integer.class,storeId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT conditions->>'discountValue' FROM coupon WHERE coupon_id=?",String.class,id)).isEqualTo("500");
        revise(id,"after-cancel",condition(from,"700")).andExpect(status().isConflict());
    }

    @Test
    void 검증실패와_다른매장접근은_아무것도_변경하지_않는다() throws Exception {
        long id=original();
        revise(id,"invalid",condition(from,"4000")).andExpect(status().isUnprocessableEntity()).andExpect(jsonPath("validation.valid").value(false));
        assertThat(jdbc.queryForObject("SELECT management_status FROM coupon WHERE coupon_id=?",String.class,id)).isEqualTo("ACTIVE");
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon WHERE store_id=?",Integer.class,storeId)).isEqualTo(1);
        mvc.perform(post(base(id)+"/cancellations").with(jwt().jwt(j -> j.subject("999999999")))).andExpect(status().isForbidden());
        mvc.perform(post(base(id)+"/revisions").header("Idempotency-Key","other").contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("condition",condition(from,"700"),"expectedRevision",1))).with(jwt().jwt(j -> j.subject("999999999")))).andExpect(status().isForbidden());
    }

    @Test
    void 동시에_같은_수정을_보내도_새버전과_승인은_하나만_생긴다() throws Exception {
        long id=original();
        try (var pool=java.util.concurrent.Executors.newFixedThreadPool(2)) {
            java.util.function.Supplier<Long> task=() -> { try {
                return JSON.readTree(revise(id,"parallel",condition(from,"700")).andExpect(status().is2xxSuccessful()).andReturn().getResponse().getContentAsString()).path("coupon").path("couponId").asLong();
            } catch(Exception error) { throw new RuntimeException(error); } };
            var first=java.util.concurrent.CompletableFuture.supplyAsync(task,pool);
            var second=java.util.concurrent.CompletableFuture.supplyAsync(task,pool);
            assertThat(first.get()).isEqualTo(second.get());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon WHERE store_id=?",Integer.class,storeId)).isEqualTo(2);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM approval WHERE store_id=?",Integer.class,storeId)).isEqualTo(2);
    }

    @Test
    void 서른번_중_스물아홉번_사용한_쿠폰은_여러번_수정해도_한번만_더_쓸수있다() throws Exception {
        long old = original();
        synced(old);
        seedUses(old, 29);
        var caller = pluginCaller();
        Instant at = from.atTime(15, 0).atZone(KST).toInstant();

        long next = revisedId(old, 1, "remaining-use", "700");
        synced(next);
        var cart = cart(caller, next);
        assertThat(plugin.applicable(caller, cart, at).coupons()).hasSize(1);
        var last = plugin.apply(caller, cart, at);
        assertThatThrownBy(() -> plugin.apply(caller, cart, at)).isInstanceOf(CouponException.class);
        plugin.use(caller, new PosPluginCouponUseRequest(caller.merchantId(), next, last.holdId(), "last-use", new BigDecimal("3800")), at);
        assertThat(plugin.applicable(caller, cart, at).coupons()).isEmpty();

        long third = revisedId(next, 2, "still-exhausted", "800");
        synced(third);
        assertThatThrownBy(() -> plugin.apply(caller, cart(caller, third), at)).isInstanceOf(CouponException.class);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon_redemption WHERE coupon_id=?", Integer.class, old)).isEqualTo(29);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM coupon_redemption WHERE coupon_id=?", Integer.class, next)).isEqualTo(1);
    }

    @Test
    void 수정전_예약과_늦게_도착한_사용도_한도에_반영하고_해제한_예약만_되돌린다() throws Exception {
        long old = original();
        synced(old);
        seedUses(old, 28);
        var caller = pluginCaller();
        Instant at = from.atTime(15, 0).atZone(KST).toInstant();
        var first = plugin.apply(caller, cart(caller, old), at);
        var second = plugin.apply(caller, cart(caller, old), at);
        long next = revisedId(old, 1, "pending-holds", "700");
        synced(next);
        var cart = cart(caller, next);
        assertThatThrownBy(() -> plugin.apply(caller, cart, at)).isInstanceOf(CouponException.class);

        plugin.use(caller, new PosPluginCouponUseRequest(caller.merchantId(), old, first.holdId(), "late-use", new BigDecimal("4000")), at);
        assertThatThrownBy(() -> plugin.apply(caller, cart, at)).isInstanceOf(CouponException.class);
        plugin.release(caller, new PosPluginCouponReleaseRequest(caller.merchantId(), second.holdId()), at);
        var last = plugin.apply(caller, cart, at);
        assertThatThrownBy(() -> plugin.apply(caller, cart, at)).isInstanceOf(CouponException.class);
        plugin.release(caller, new PosPluginCouponReleaseRequest(caller.merchantId(), last.holdId()), at);
        assertThat(plugin.applicable(caller, cart, at).coupons()).hasSize(1);
    }

    private void synced(long couponId) {
        jdbc.update("UPDATE coupon SET pos_coupon_code=?,pos_sync_status='SYNCED' WHERE coupon_id=?", "NSG-" + couponId, couponId);
    }

    private void seedUses(long couponId, int count) {
        jdbc.update("""
                INSERT INTO coupon_redemption(store_id,integration_id,external_event_id,pos_coupon_code,coupon_id,
                    event_type,discount_amount,order_amount,occurred_at,received_at)
                SELECT ?,?, 'plugin-order:seed-' || ? || '-' || n, ?,?, 'USE',500,4000,now(),now()
                FROM generate_series(1,?) AS n
                """, storeId, posId, couponId, "NSG-" + couponId, couponId, count);
    }

    private PosPluginCaller pluginCaller() {
        jdbc.update("INSERT INTO pos_menu_mapping(store_id,integration_id,pos_menu_code,pos_name,menu_id,status) VALUES (?,?,?,'카페라떼',?,'MAPPED')",
                storeId, posId, com.nansogong.service.PosMenuClient.menuCode("카페라떼"), latteId);
        String merchant = jdbc.queryForObject("SELECT external_store_id FROM integration WHERE integration_id=?", String.class, posId);
        return new PosPluginCaller(storeId, posId, merchant);
    }

    private PosPluginCouponCartRequest cart(PosPluginCaller caller, long couponId) {
        return new PosPluginCouponCartRequest(caller.merchantId(), List.of(new PosPluginCouponCartRequest.Line("latte", "카페라떼", 1, 4500L)), couponId);
    }

    private long revisedId(long couponId, int revision, String key, String discount) throws Exception {
        String response = revise(couponId, key, condition(from, discount), revision).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return JSON.readTree(response).path("coupon").path("couponId").asLong();
    }

    private long original() throws Exception {
        Long suggestionId=suggestions.save(Suggestion.createByAi(storeId,"manage-"+UUID.randomUUID(),1,null,SuggestionType.COUPON,1,"쿠폰","근거",condition(from,"500"),Map.of(),null,LocalDate.now(KST),null)).getId();
        String response=mvc.perform(post("/api/stores/"+storeId+"/coupons/suggestions/"+suggestionId+"/decisions").contentType(MediaType.APPLICATION_JSON).content("{\"decision\":\"APPROVED\"}").with(jwt().jwt(j -> j.subject(memberId.toString())))).andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(response).path("coupon").path("couponId").asLong();
    }
    private String base(long id) { return "/api/stores/"+storeId+"/coupons/"+id; }
    private ResultActions revise(long id,String key,Map<String,Object> condition) throws Exception {
        return revise(id, key, condition, 1);
    }
    private ResultActions revise(long id,String key,Map<String,Object> condition,int revision) throws Exception {
        return mvc.perform(post(base(id)+"/revisions").header("Idempotency-Key",key).contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("condition",condition,"expectedRevision",revision))).with(jwt().jwt(j -> j.subject(memberId.toString()))));
    }
    private ResultActions cancel(long id) throws Exception { return mvc.perform(post(base(id)+"/cancellations").with(jwt().jwt(j -> j.subject(memberId.toString())))); }

    private Map<String, Object> condition(LocalDate start, String discount) {
        return condition(start, discount, 30);
    }

    private Map<String, Object> condition(LocalDate start, String discount, int issueQty) {
        Map<String, Object> c = new HashMap<>();
        c.put("name", "평일 오후 라떼 " + discount + "원 할인");
        c.put("goal", "SLOW_HOURS");
        c.put("menuIds", List.of(latteId));
        c.put("discountType", "AMOUNT");
        c.put("discountValue", discount);
        c.put("validFrom", start.toString());
        c.put("validTo", start.plusDays(6).toString());
        c.put("timeRanges", List.of(Map.of("start", "14:00", "end", "17:00")));
        c.put("daysOfWeek", List.of());
        c.put("issueQty", issueQty);
        c.put("usageLimitQty", null);
        c.put("reason", "한가한 오후 방문을 늘립니다");
        return c;
    }

}
