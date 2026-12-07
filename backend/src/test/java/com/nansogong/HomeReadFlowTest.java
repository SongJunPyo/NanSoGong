package com.nansogong;

import com.nansogong.dto.HomeEventResponse;
import com.nansogong.dto.HomeHolidayResponse;
import com.nansogong.dto.WeatherResponse;
import com.nansogong.exception.WeatherLookupException;
import com.nansogong.model.InventoryItem;
import com.nansogong.model.InventoryStockCount;
import com.nansogong.model.ItemType;
import com.nansogong.model.ItemUnit;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.InventoryItemRepository;
import com.nansogong.repository.InventoryStockCountRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.HomeEventService;
import com.nansogong.service.HomeHolidayService;
import com.nansogong.service.WeatherService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.domain.PageImpl;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.nullValue;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 실제 로그인·DB·매출/재고/발주 service를 연결한다. 날씨·공휴일·행사 외부 연동만 대체한다. */
@SpringBootTest(properties = {"app.verification.mode=mock", "app.inventory.deduct-job-enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class HomeReadFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    @Autowired MockMvc mvc;
    @Autowired MemberRepository members;
    @Autowired StoreRepository stores;
    @Autowired InventoryItemRepository items;
    @Autowired InventoryStockCountRepository counts;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    @MockitoBean WeatherService weather;
    @MockitoBean HomeHolidayService holidays;
    @MockitoBean HomeEventService events;
    private Long storeId, itemId;
    private String token, base;
    private LocalDate today;

    @BeforeEach void setup() throws Exception {
        String loginId = "home" + UUID.randomUUID().toString().substring(0, 12);
        Member member = members.saveAndFlush(Member.create(loginId, passwords.encode("HomeTest123!"), "홈테스트", "01000000000"));
        storeId = stores.saveAndFlush(Store.createVerified(member.getId(), "%09d8".formatted(member.getId()),
                "홈테스트매장", "테스트", LocalDate.of(2000, 1, 1))).getId();
        itemId = items.saveAndFlush(InventoryItem.create(storeId, "우유", ItemType.INGREDIENT, "유제품", ItemUnit.ML,
                "팩", new BigDecimal("1000"))).getId();
        token = login(loginId);
        base = "/api/stores/" + storeId;
        today = LocalDate.now(SEOUL);
        when(weather.get(anyLong(), eq(storeId))).thenReturn(new WeatherResponse(storeId, "KMA", true, null));
        when(holidays.get(anyLong(), eq(storeId), anyInt(), anyInt(), any())).thenReturn(new HomeHolidayResponse(
                storeId, "KASI", true, today.getYear(), today.getMonthValue(), Instant.now(),
                new PageImpl<>(List.of(new HomeHolidayResponse.Holiday(today, "테스트 공휴일")))));
        when(events.get(anyLong(), eq(storeId), anyInt(), anyInt(), anyInt(), any())).thenReturn(new HomeEventResponse(
                storeId, "TOUR_API", true, today.getYear(), today.getMonthValue(), 3000, Instant.now(), 0,
                new PageImpl<>(List.of(new HomeEventResponse.LocalEvent("test-festival", "테스트 행사", today, today.plusDays(1), "", 37, 127, 100)))));
    }

    @Test void loginThenReadsActualSalesAndLastWeeksComparisonWithoutExposingMemberFields() throws Exception {
        Long posId = jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', now(), now()) RETURNING integration_id
                """, Long.class, storeId, UUID.randomUUID().toString());
        sale(posId, today.minusWeeks(1), 5000);
        sale(posId, today, 10000);
        String body = call(get(base + "/home")).andExpect(status().isOk())
                .andExpect(jsonPath("$.businessDate").value(today.toString()))
                .andExpect(jsonPath("$.sales.available").value(true))
                .andExpect(jsonPath("$.comparisonBasis").value("SAME_WEEKDAY_LAST_WEEK_SAME_TIME"))
                .andExpect(jsonPath("$.sales.data.totals.salesAmount").value(10000))
                .andExpect(jsonPath("$.sales.data.comparison.totals.salesAmount").value(5000))
                .andExpect(jsonPath("$.sales.data.comparison.salesAmount.rate").value(100.0))
                .andExpect(jsonPath("$.weather.data.mock").value(true))
                .andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("ownerName", "bizRegNo", "accessToken", "authRef");
    }

    @Test void unreceivedSalesRemainNullRatherThanBecomingZero() throws Exception {
        call(get(base + "/home")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sales.available").value(true))
                .andExpect(jsonPath("$.sales.data.totals.salesAmount").value(nullValue()))
                .andExpect(jsonPath("$.sales.data.totals.orderCount").value(nullValue()));
    }

    @Test void weatherFailureDoesNotHideTheOtherSections() throws Exception {
        when(weather.get(anyLong(), eq(storeId))).thenThrow(new WeatherLookupException(HttpStatus.SERVICE_UNAVAILABLE,
                "WEATHER_UNAVAILABLE", "날씨를 불러올 수 없어요"));
        call(get(base + "/home")).andExpect(status().isOk())
                .andExpect(jsonPath("$.sales.available").value(true))
                .andExpect(jsonPath("$.weather.available").value(false))
                .andExpect(jsonPath("$.weather.data").value(nullValue()))
                .andExpect(jsonPath("$.weather.error.code").value("WEATHER_UNAVAILABLE"));
    }

    @Test void actualManualOrderAppearsThenDisappearsWhenFullyReceived() throws Exception {
        String created = call(post(base + "/purchase-orders").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("supplierName", "테스트공급처",
                        "expectedArrival", today.toString(), "lines", List.of(Map.of("itemId", itemId, "quantity", 2,
                                "unitPrice", 2500, "productName", "우유 1L"))))))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        Long orderId = JSON.readTree(created).path("id").asLong();
        Long lineId = JSON.readTree(created).path("lines").get(0).path("id").asLong();
        call(get(base + "/home/briefing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.data.content[0].status").value("NOT_INITIALIZED"))
                .andExpect(jsonPath("$.inventory.data.content[0].estimatedQty").value(nullValue()))
                .andExpect(jsonPath("$.receiving.data.totalElements").value(1))
                .andExpect(jsonPath("$.receiving.data.content[0].id").value(orderId))
                .andExpect(jsonPath("$.summarySource").value("SERVER_DATA"))
                .andExpect(jsonPath("$.aiAnalysis.available").value(true))      // AI 결과가 없어도 칸은 정상 (#165)
                .andExpect(jsonPath("$.aiAnalysis.data.result").value(nullValue()))
                .andExpect(jsonPath("$.aiAnalysis.data.stale").value(false))
                .andExpect(jsonPath("$.suggestions.available").value(true))
                .andExpect(jsonPath("$.suggestions.data.totalElements").value(0));
        call(calendar()).andExpect(status().isOk()).andExpect(jsonPath("$.entries.totalElements").value(3))
                .andExpect(jsonPath("$.complete").value(true));

        call(post(base + "/purchase-orders/" + orderId + "/receipts").header("Idempotency-Key", UUID.randomUUID().toString())
                .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("lines",
                        List.of(Map.of("purchaseOrderItemId", lineId, "arrivedQty", 2, "normalQty", 2))))))
                .andExpect(status().isCreated());
        call(get(base + "/home/briefing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.receiving.data.totalElements").value(0));
        call(calendar()).andExpect(status().isOk()).andExpect(jsonPath("$.entries.totalElements").value(2));
    }

    @Test void repeatedQueriesNeverCreateOrUpdateBusinessRecords() throws Exception {
        Integer before = jdbc.queryForObject("SELECT count(*) FROM inventory_transaction WHERE store_id = ?", Integer.class, storeId);
        for (int i = 0; i < 2; i++) {
            call(get(base + "/home/briefing")).andExpect(status().isOk());
            call(calendar()).andExpect(status().isOk());
        }
        assertThat(jdbc.queryForObject("SELECT count(*) FROM inventory_transaction WHERE store_id = ?", Integer.class, storeId)).isEqualTo(before);
        assertThat(jdbc.queryForObject("SELECT count(*) FROM suggestion WHERE store_id = ?", Integer.class, storeId)).isZero();
    }

    @Test void aPositiveStockWithoutAThresholdDoesNotInflateTheOwnerActionCount() throws Exception {
        Long noThresholdId = items.saveAndFlush(InventoryItem.create(storeId, "기준미산정원두", ItemType.INGREDIENT, "원두", ItemUnit.G,
                "봉", new BigDecimal("1000"))).getId();
        counts.saveAndFlush(InventoryStockCount.initial(storeId, noThresholdId, new BigDecimal("1000"), Instant.now().minusSeconds(60), null));
        call(get(base + "/home/briefing")).andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.data.totalElements").value(1))
                .andExpect(jsonPath("$.inventory.data.content[0].itemId").value(itemId))
                .andExpect(jsonPath("$.dataSummary[0]").value("재고 기록 확인 또는 발주 검토 대상이 1개 품목이에요."));
    }

    @Test void inventoryAndReceivingPagingCanBeChangedSeparatelyThroughTheApi() throws Exception {
        for (String name : List.of("원두", "종이컵")) {
            items.saveAndFlush(InventoryItem.create(storeId, name, ItemType.INGREDIENT, null, ItemUnit.EA, "개", BigDecimal.ONE));
        }
        for (int i = 0; i < 3; i++) {
            call(post(base + "/purchase-orders").header("Idempotency-Key", UUID.randomUUID().toString())
                    .contentType(MediaType.APPLICATION_JSON).content(JSON.writeValueAsString(Map.of("supplierName", "페이지검증공급처",
                            "lines", List.of(Map.of("itemId", itemId, "quantity", 1, "unitPrice", 2500, "productName", "우유 1L"))))))
                    .andExpect(status().isCreated());
        }
        call(get(base + "/home/briefing").param("inventoryPage", "1").param("inventorySize", "1")
                .param("receivingPage", "0").param("receivingSize", "2")).andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.data.number").value(1)).andExpect(jsonPath("$.inventory.data.size").value(1))
                .andExpect(jsonPath("$.inventory.data.totalElements").value(3))
                .andExpect(jsonPath("$.receiving.data.number").value(0)).andExpect(jsonPath("$.receiving.data.size").value(2))
                .andExpect(jsonPath("$.receiving.data.totalElements").value(3));
        call(get(base + "/home/briefing").param("inventoryPage", "0").param("inventorySize", "2")
                .param("receivingPage", "1").param("receivingSize", "1")).andExpect(status().isOk())
                .andExpect(jsonPath("$.inventory.data.number").value(0)).andExpect(jsonPath("$.inventory.data.size").value(2))
                .andExpect(jsonPath("$.receiving.data.number").value(1)).andExpect(jsonPath("$.receiving.data.size").value(1));
    }

    @Test void rejectsAnotherOwnersStoreAndAnonymousRequestsBeforeCallingUpstream() throws Exception {
        String loginId = "other" + UUID.randomUUID().toString().substring(0, 12);
        members.saveAndFlush(Member.create(loginId, passwords.encode("HomeTest123!"), "다른회원", "01000000001"));
        String otherToken = login(loginId);
        clearInvocations(weather, holidays, events);
        for (String path : List.of(base + "/home", base + "/home/briefing", base + "/home/calendar?year=2026&month=12")) {
            mvc.perform(get(path).header("Authorization", "Bearer " + otherToken)).andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("FORBIDDEN")).andExpect(jsonPath("$.message").isNotEmpty());
            mvc.perform(get(path)).andExpect(status().isUnauthorized());
        }
        verifyNoInteractions(weather, holidays, events);
    }

    @Test void invalidInputsReturnAnActionableErrorBodyBeforeUpstreamCalls() throws Exception {
        for (String path : List.of(base + "/home/calendar", base + "/home/calendar?year=no&month=1",
                base + "/home/calendar?year=2026&month=13", base + "/home/calendar?year=2026&month=12&radiusMeters=0",
                base + "/home/briefing?inventorySize=101", base + "/home/briefing?inventoryPage=-1",
                base + "/home/briefing?receivingSize=0", base + "/home/briefing?receivingPage=-1")) {
            call(get(path)).andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("HOME_INVALID_REQUEST"))
                    .andExpect(jsonPath("$.message").isNotEmpty());
        }
        verifyNoInteractions(weather, holidays, events);
    }

    @Test void swaggerPublishesTheThreeContractsAlongsideTheExistingHomeApis() throws Exception {
        String body = mvc.perform(get("/v3/api-docs")).andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        var paths = JSON.readTree(body).path("paths");
        for (String path : List.of("/api/stores/{storeId}/home", "/api/stores/{storeId}/home/briefing",
                "/api/stores/{storeId}/home/calendar", "/api/stores/{storeId}/home/holidays", "/api/stores/{storeId}/home/local-events")) {
            assertThat(paths.has(path)).as(path).isTrue();
        }
    }

    private MockHttpServletRequestBuilder calendar() {
        return get(base + "/home/calendar").param("year", String.valueOf(today.getYear()))
                .param("month", String.valueOf(today.getMonthValue()));
    }

    private ResultActions call(MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private String login(String loginId) throws Exception {
        String body = mvc.perform(post("/api/auth/login").header("X-Nansogong-Auth", "1").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsString(Map.of("loginId", loginId, "password", "HomeTest123!"))))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        return JSON.readTree(body).path("accessToken").asString();
    }

    private void sale(Long posId, LocalDate day, int amount) {
        // 오전에도 당일 주문이 미래 매출로 제외되지 않도록 한국 자정에 발생한 판매로 만든다.
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date,
                    total_amount, discount_amount, status, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, 0, 'COMPLETED', now(), '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, storeId, posId, UUID.randomUUID().toString(), Timestamp.from(day.atStartOfDay(SEOUL).toInstant()),
                Date.valueOf(day), amount);
        jdbc.update("""
                INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name,
                    quantity, canceled_quantity, unit_price, discount_amount, amount)
                VALUES (?, ?, 1, 'HOME_MENU', '테스트메뉴', 1, 0, ?, 0, ?)
                """, storeId, orderId, amount, amount);
    }
}
