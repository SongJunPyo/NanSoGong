package com.nansogong;

import com.nansogong.dto.PosOrder;
import com.nansogong.dto.RecipeSaveRequest;
import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.InventoryTransaction;
import com.nansogong.model.InventoryTransactionType;
import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.SalesDeductStatus;
import com.nansogong.model.SalesOrderStatus;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.InventoryTransactionRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.SalesOrderItemRepository;
import com.nansogong.repository.SalesOrderRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.InventoryDeductJob;
import com.nansogong.service.InventoryDeductService;
import com.nansogong.service.PosMenuClient;
import com.nansogong.service.RecipeService;
import com.nansogong.service.SalesService;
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
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * POS 메뉴 연결 → 판매 차감 (#94 · #90): 연결 전에 들어온 판매는 NEEDS_FIX, 화면 API 로 연결 · 제외한 뒤
 * NEEDS_FIX 재시도 작업이 돌면 DONE · SKIPPED 가 된다.
 * 판매 저장(saveOrders)이 주문마다 새 트랜잭션으로 커밋해서 @Transactional 없이 커밋한다 (InventoryDeductFlowTest 와 같은 이유).
 * 테스트에서는 차감 작업이 꺼져 있어서 작업을 직접 만들어 부른다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class PosMenuMappingDeductFlowTest {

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
    @Autowired SalesService salesService;
    @Autowired InventoryDeductService inventoryDeductService;
    @Autowired SalesOrderRepository salesOrderRepository;
    @Autowired SalesOrderItemRepository salesOrderItemRepository;
    @Autowired InventoryTransactionRepository inventoryTransactionRepository;
    @Autowired JdbcTemplate jdbc;

    InventoryDeductJob job;
    MockMvc mockMvc;
    Long memberId, storeId, posId, beanId, americanoId, shotId, latteId;
    String base;

    @BeforeEach
    void setUp() {
        POS.reset();
        job = new InventoryDeductJob(salesService, inventoryDeductService, inventoryTransactionRepository);   // 테스트에서는 작업 빈이 꺼져 있다
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(
                Member.create("d" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "차감카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        posId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-DED-" + storeId, "test/ref")).getId();
        base = "/api/stores/" + storeId + "/integrations/" + posId + "/pos-menu-mappings";

        americanoId = menuRepository.save(Menu.create(storeId, "아메리카노", "커피", new BigDecimal("4500"), MenuSource.MANUAL)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, americanoId, "샷 추가", new BigDecimal("500"), MenuSource.MANUAL)).getId();
        latteId = menuRepository.save(Menu.create(storeId, "카페 라떼", "커피", new BigDecimal("5000"), MenuSource.MANUAL)).getId();   // 레시피 없음
        beanId = jdbc.queryForObject(
                "INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '원두', 'INGREDIENT', 'G') RETURNING item_id", Long.class, storeId);
        recipe(americanoId, "18");
        recipe(shotId, "9");
    }

    @Test
    void 연결_전_판매는_NEEDS_FIX_화면에서_연결_제외하면_재시도에서_DONE_SKIPPED() throws Exception {
        // 아메리카노 2잔 + 잔마다 샷 1 · 사이즈업 1, 크로플 1개, 카페라떼 1잔
        Long americanoSale = sale("D-1", new PosOrder.Line("아메리카노", "아메리카노", 2, 0, new BigDecimal("4500"), BigDecimal.ZERO, List.of(
                new PosOrder.Option("추가:샷 추가", "샷 추가", 1, new BigDecimal("500")),
                new PosOrder.Option("추가:사이즈업", "사이즈업", 1, new BigDecimal("700")))));
        Long croffleSale = sale("D-2", new PosOrder.Line("크로플", "크로플", 1, 0, new BigDecimal("4800"), BigDecimal.ZERO, List.of()));
        Long latteSale = sale("D-3", new PosOrder.Line("카페라떼", "카페라떼", 1, 0, new BigDecimal("5000"), BigDecimal.ZERO, List.of()));

        // 연결 전: 1분 작업이 돌면 셋 다 NEEDS_FIX, 장부 없음
        runPendingJob();
        assertThat(List.of(americanoSale, croffleSale, latteSale)).allSatisfy(id -> assertThat(deductStatus(id)).isEqualTo(SalesDeductStatus.NEEDS_FIX));
        assertThat(processingError(americanoSale)).contains("아메리카노");
        assertThat(saleLedger(americanoSale)).isEmpty();

        // 사장님이 화면에서: 불러오기 → 아메리카노 · 샷 연결, 사이즈업 · 크로플 제외, 카페라떼 연결
        perform(post(base + "/sync")).andExpect(status().isOk());
        JsonNode list = list();
        change(row(list, "아메리카노", ""), "{\"status\":\"MAPPED\",\"menuId\":" + americanoId + "}");
        change(row(list, "아메리카노", "추가:샷 추가"), "{\"status\":\"MAPPED\",\"menuId\":" + shotId + "}");
        change(row(list, "아메리카노", "추가:사이즈업"), "{\"status\":\"EXCLUDED\"}");
        change(row(list, "크로플", ""), "{\"status\":\"EXCLUDED\"}");
        change(row(list, "카페라떼", ""), "{\"status\":\"MAPPED\",\"menuId\":" + latteId + "}");

        // 1시간 작업: NEEDS_FIX 를 끝까지 다시 시도한다 (다른 테스트가 남긴 NEEDS_FIX 도 함께 돈다)
        job.retryNeedsFix(200);

        assertThat(deductStatus(americanoSale)).isEqualTo(SalesDeductStatus.DONE);
        assertThat(processingError(americanoSale)).isNull();
        assertThat(saleLedger(americanoSale)).singleElement().satisfies(t -> {
            assertThat(t.getItemId()).isEqualTo(beanId);
            assertThat(t.getQtyDelta()).isEqualByComparingTo("-54");   // (원두 18 + 샷 9 + 사이즈업 제외 0) × 2잔
        });
        assertThat(deductStatus(croffleSale)).isEqualTo(SalesDeductStatus.SKIPPED);
        assertThat(saleLedger(croffleSale)).isEmpty();
        assertThat(deductStatus(latteSale)).isEqualTo(SalesDeductStatus.NEEDS_FIX);    // 연결은 됐지만 레시피 없음
        assertThat(processingError(latteSale)).contains("레시피 없음");
        assertThat(row(list(), "카페라떼", "").get("recipeReady").asBoolean()).isFalse();   // 화면이 같은 이유를 미리 보여 준다

        // 다시 돌려도 한 번만 반영된다
        job.retryNeedsFix(200);
        assertThat(saleLedger(americanoSale)).hasSize(1);
    }

    @Test
    void POS_메뉴_목록에_없고_판매에만_나온_코드도_미연결로_생겨_연결할_수_있다() throws Exception {
        // PR #95 리뷰: 연결 행이 불러오기로만 생기면 POS /menus 에 없는 코드는 화면에 안 나와 계속 NEEDS_FIX 였다
        // M777 시즌 음료 (+ 이름 없는 옵션 O777) 은 POS 메뉴 목록(목업)에 없다. 불러오기 없이 판매만 들어온다
        Long sale = sale("D-7", new PosOrder.Line("M777", "시즌 음료", 1, 0, new BigDecimal("6000"), BigDecimal.ZERO, List.of(
                new PosOrder.Option("O777", null, 1, BigDecimal.ZERO))));
        sale("D-8", new PosOrder.Line("M777", "시즌 음료", 2, 0, new BigDecimal("6000"), BigDecimal.ZERO, List.of()));   // 같은 코드 다시: 행은 그대로

        JsonNode list = list();
        assertThat(list.at("/mappings/totalElements").asInt()).isEqualTo(2);
        JsonNode season = row(list, "M777", "");
        assertThat(season.get("status").asString()).isEqualTo("UNMAPPED");
        assertThat(season.get("posName").asString()).isEqualTo("시즌 음료");              // 판매 당시 이름
        assertThat(row(list, "M777", "O777").get("posName").asString()).isEqualTo("O777"); // 옵션 이름이 없으면 코드

        runPendingJob();
        assertThat(deductStatus(sale)).isEqualTo(SalesDeductStatus.NEEDS_FIX);

        change(season, "{\"status\":\"MAPPED\",\"menuId\":" + americanoId + "}");
        change(row(list, "M777", "O777"), "{\"status\":\"EXCLUDED\"}");
        sale("D-9", new PosOrder.Line("M777", "시즌 음료 (리뉴얼)", 1, 0, new BigDecimal("6000"), BigDecimal.ZERO, List.of()));

        job.retryNeedsFix(200);
        assertThat(deductStatus(sale)).isEqualTo(SalesDeductStatus.DONE);
        assertThat(saleLedger(sale)).singleElement().satisfies(t -> assertThat(t.getQtyDelta()).isEqualByComparingTo("-18"));
        JsonNode after = row(list(), "M777", "");
        assertThat(after.get("status").asString()).isEqualTo("MAPPED");                    // 연결 뒤 판매는 행을 건드리지 않는다
        assertThat(after.get("posName").asString()).isEqualTo("시즌 음료");
    }

    @Test
    void 구분자가_든_옵션을_각각_연결하면_판매도_해당_옵션의_재료만_차감한다() throws Exception {
        Long doubleShotId = menuRepository.save(Menu.createOption(storeId, americanoId, "더블 샷",
                new BigDecimal("1000"), MenuSource.MANUAL)).getId();
        recipe(doubleShotId, "18");
        POS.items.set("[{\"id\":\"1\",\"title\":\"아메리카노\",\"options\":["
                + "{\"title\":\"추가:샷\",\"choices\":[{\"title\":\"더블\"},{\"title\":\"더블\"}]},"
                + "{\"title\":\"추가\",\"choices\":[{\"title\":\"샷:더블\"}]}]}]");

        perform(post(base + "/sync")).andExpect(status().isOk());
        JsonNode mappings = list();
        assertThat(mappings.at("/mappings/totalElements").asInt()).isEqualTo(3);   // 같은 조합은 한 행, 다른 조합은 별개
        change(row(mappings, "아메리카노", ""), "{\"status\":\"MAPPED\",\"menuId\":" + americanoId + "}");
        change(row(mappings, "아메리카노", "추가\\:샷:더블"), "{\"status\":\"MAPPED\",\"menuId\":" + shotId + "}");
        change(row(mappings, "아메리카노", "추가:샷\\:더블"), "{\"status\":\"MAPPED\",\"menuId\":" + doubleShotId + "}");

        Long first = sale("D-COLON-1", new PosOrder.Line(PosMenuClient.menuCode(" 아메리카노 "), "아메리카노", 1, 0,
                new BigDecimal("4500"), BigDecimal.ZERO, List.of(
                new PosOrder.Option(PosMenuClient.optionCode(" 추가:샷 ", " 더블 "), "더블", 1, new BigDecimal("500")))));
        Long second = sale("D-COLON-2", new PosOrder.Line(PosMenuClient.menuCode("아메리카노"), "아메리카노", 1, 0,
                new BigDecimal("4500"), BigDecimal.ZERO, List.of(
                new PosOrder.Option(PosMenuClient.optionCode("추가", "샷:더블"), "샷:더블", 1, new BigDecimal("1000")))));

        runPendingJob();

        assertThat(deductStatus(first)).isEqualTo(SalesDeductStatus.DONE);
        assertThat(deductStatus(second)).isEqualTo(SalesDeductStatus.DONE);
        assertThat(saleLedger(first)).singleElement().satisfies(t -> assertThat(t.getQtyDelta()).isEqualByComparingTo("-27"));
        assertThat(saleLedger(second)).singleElement().satisfies(t -> assertThat(t.getQtyDelta()).isEqualByComparingTo("-36"));
        assertThat(list().at("/mappings/totalElements").asInt()).isEqualTo(3);
    }

    // ---- 도우미 ----

    private void recipe(Long menuId, String beanGram) {
        recipeService.saveRecipe(memberId, storeId, menuId,
                new RecipeSaveRequest(List.of(new RecipeSaveRequest.Line(beanId, new BigDecimal(beanGram), null))));
    }

    /** POS 판매 1건 저장 → 그 판매 항목 번호 (차감 상태 PENDING) */
    private Long sale(String orderId, PosOrder.Line line) {
        salesService.saveOrders(storeId, posId, List.of(new PosOrder(orderId, Instant.parse("2026-11-29T03:00:00Z"), null,
                SalesOrderStatus.COMPLETED, new BigDecimal("10000"), null, null, null, Map.of("posOrderId", orderId), List.of(line))));
        Long salesOrderId = salesOrderRepository.findByIntegrationIdAndExternalOrderId(posId, orderId).orElseThrow().getId();
        return salesOrderItemRepository.findBySalesOrderIdOrderByLineNo(salesOrderId).getFirst().getId();
    }

    /** 1분 작업 한 회차는 모든 매장의 오래된 PENDING 부터 처리해서, 다른 테스트가 남긴 PENDING 이 없어질 때까지 (최대 20번) 돌린다 */
    private void runPendingJob() {
        for (int i = 0; i < 20; i++) {
            job.deductSales();
            if (salesService.findItemIdsByDeductStatus(SalesDeductStatus.PENDING, 0, 1).isEmpty()) {
                return;
            }
        }
    }

    private SalesDeductStatus deductStatus(Long salesOrderItemId) {
        return salesOrderItemRepository.findById(salesOrderItemId).orElseThrow().getDeductStatus();
    }

    private String processingError(Long salesOrderItemId) {
        return salesOrderItemRepository.findById(salesOrderItemId).orElseThrow().getProcessingError();
    }

    private List<InventoryTransaction> saleLedger(Long salesOrderItemId) {
        return inventoryTransactionRepository.findBySalesOrderItemIdAndTxnTypeOrderById(salesOrderItemId, InventoryTransactionType.SALE);
    }

    private JsonNode list() throws Exception {
        String body = perform(get(base + "?size=100")).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return JSON.readTree(body);
    }

    private void change(JsonNode row, String body) throws Exception {
        perform(put(base + "/" + row.get("mappingId").asLong()).contentType(MediaType.APPLICATION_JSON).content(body))
                .andExpect(status().isOk());
    }

    private ResultActions perform(MockHttpServletRequestBuilder request) throws Exception {
        return mockMvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private static JsonNode row(JsonNode list, String posMenuCode, String posOptionCode) {
        for (JsonNode row : list.at("/mappings/content")) {
            if (row.get("posMenuCode").asString().equals(posMenuCode) && row.get("posOptionCode").asString().equals(posOptionCode)) {
                return row;
            }
        }
        throw new AssertionError("목록에 없음: " + posMenuCode + " / " + posOptionCode);
    }
}
