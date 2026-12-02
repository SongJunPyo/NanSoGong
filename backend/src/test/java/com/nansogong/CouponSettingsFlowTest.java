package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.AuthSessionService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 쿠폰 운영 설정 (#149): 처음 조회(기본값) → 저장 → 다시 조회, 다른 매장 · 잘못된 입력 거절, 예전 데모 값 읽기 */
@SpringBootTest(properties = {"app.inventory.deduct-job-enabled=false"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class CouponSettingsFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    @Autowired private MockMvc mvc;
    @Autowired private JdbcTemplate jdbc;
    @Autowired private MemberRepository members;
    @Autowired private StoreRepository stores;
    @Autowired private MenuRepository menus;
    @Autowired private AuthSessionService sessions;

    private Store store;
    private Store otherStore;
    private String token;
    private long latteId;
    private long shotId;
    private long otherMenuId;

    @BeforeEach void setup() {
        jdbc.execute("TRUNCATE TABLE member CASCADE"); // Testcontainers 전용 DB
        Member owner = members.saveAndFlush(Member.create("couponowner", "test-hash", "테스트", "01000000000"));
        Member other = members.saveAndFlush(Member.create("couponother", "test-hash", "다른사장", "01000000001"));
        store = stores.saveAndFlush(Store.createVerified(owner.getId(), "1234567890", "쿠폰카페", "테스트", LocalDate.of(2020, 1, 1)));
        otherStore = stores.saveAndFlush(Store.createVerified(other.getId(), "1234567891", "다른카페", "다른사장", LocalDate.of(2020, 1, 1)));
        latteId = menus.save(Menu.create(store.getId(), "카페라떼", "커피", new BigDecimal("5000"), MenuSource.POS)).getId();
        shotId = menus.save(Menu.createOption(store.getId(), latteId, "샷 추가", new BigDecimal("500"), MenuSource.POS)).getId();
        otherMenuId = menus.save(Menu.create(otherStore.getId(), "아메리카노", "커피", new BigDecimal("4000"), MenuSource.POS)).getId();
        token = sessions.create(owner, false).access().accessToken();
    }

    @Test void firstReadSaveAndReadAgain() throws Exception {
        call(get(url(store))).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(false))
                .andExpect(jsonPath("$.goal").doesNotExist())
                .andExpect(jsonPath("$.excludedMenuIds").isEmpty())
                .andExpect(jsonPath("$.readjustLimit").value(2));

        // 같은 메뉴를 두 번 보내면 한 번만 저장한다
        call(put(url(store)), body("SLOW_MENUS", 300000, List.of(latteId, latteId), List.of(range("12:00", "13:00")), 1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.excludedMenuIds", contains((int) latteId)));

        call(get(url(store))).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.goal").value("SLOW_MENUS"))
                .andExpect(jsonPath("$.monthlyBudget").value(300000))
                .andExpect(jsonPath("$.excludedHours[0].start").value("12:00"))
                .andExpect(jsonPath("$.excludedHours[0].end").value("13:00"))
                .andExpect(jsonPath("$.readjustLimit").value(1));

        // DB 에는 camelCase 키 · "HH:mm" 문자열로 들어간다 (Python 맥락 · 데모 데이터와 같은 모양)
        String raw = jdbc.queryForObject("SELECT coupon_settings::text FROM store WHERE store_id = ?", String.class, store.getId());
        var saved = JSON.readTree(raw);
        assertThat(saved.path("goal").asString()).isEqualTo("SLOW_MENUS");
        assertThat(saved.path("excludedHours").get(0).path("start").asString()).isEqualTo("12:00");
        assertThat(saved.path("readjustLimit").asInt()).isEqualTo(1);
    }

    @Test void otherStoreIsForbidden() throws Exception {
        call(get(url(otherStore))).andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("FORBIDDEN"));
        call(put(url(otherStore)), body("SLOW_MENUS", 1000, List.of(), List.of(), 2)).andExpect(status().isForbidden());
        assertThat(jdbc.queryForObject("SELECT coupon_settings IS NULL FROM store WHERE store_id = ?", Boolean.class, otherStore.getId())).isTrue();
    }

    @Test void invalidInputIsRejected() throws Exception {
        // 다른 매장 메뉴 · 옵션 메뉴 · 없는 메뉴
        for (long menuId : new long[]{otherMenuId, shotId, 999_999L}) {
            call(put(url(store)), body("SLOW_MENUS", 1000, List.of(menuId), List.of(), 2))
                    .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COUPON_EXCLUDED_MENU_INVALID"));
        }
        // 시간 역순 · 같은 시각
        call(put(url(store)), body("SLOW_MENUS", 1000, List.of(), List.of(range("13:00", "12:00")), 2))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COUPON_SETTINGS_INVALID"));
        call(put(url(store)), body("SLOW_MENUS", 1000, List.of(), List.of(range("12:00", "12:00")), 2))
                .andExpect(status().isBadRequest());
        // 예산 음수 · 소수 · 재조정 한도 0 · 3 · 없는 목표
        call(put(url(store)), body("SLOW_MENUS", -1, List.of(), List.of(), 2)).andExpect(status().isBadRequest());
        call(put(url(store)), body("SLOW_MENUS", new BigDecimal("1000.5"), List.of(), List.of(), 2)).andExpect(status().isBadRequest());
        call(put(url(store)), body("SLOW_MENUS", 1000, List.of(), List.of(), 0)).andExpect(status().isBadRequest());
        call(put(url(store)), body("SLOW_MENUS", 1000, List.of(), List.of(), 3)).andExpect(status().isBadRequest());
        call(put(url(store)), body("BIG_SALE", 1000, List.of(), List.of(), 2))
                .andExpect(status().isBadRequest()).andExpect(jsonPath("$.code").value("COUPON_SETTINGS_INVALID"));
        // 제외 시간대 6개
        call(put(url(store)), body("SLOW_MENUS", 1000, List.of(), List.of(range("01:00", "02:00"), range("02:00", "03:00"),
                range("03:00", "04:00"), range("04:00", "05:00"), range("05:00", "06:00"), range("06:00", "07:00")), 2))
                .andExpect(status().isBadRequest());

        assertThat(jdbc.queryForObject("SELECT coupon_settings IS NULL FROM store WHERE store_id = ?", Boolean.class, store.getId())).isTrue();
    }

    @Test void legacyDemoValueIsReadWithoutFailing() throws Exception {
        // infra/demo-data/10_account_store.sql 이 넣는 모양: 목표가 한글 문장
        jdbc.update("UPDATE store SET coupon_settings = ?::jsonb WHERE store_id = ?",
                "{\"goal\":\"한가한 시간대 매출\",\"monthlyBudget\":300000,\"excludedMenuIds\":[],\"excludedHours\":[],\"readjustLimit\":1}", store.getId());
        call(get(url(store))).andExpect(status().isOk())
                .andExpect(jsonPath("$.configured").value(true))
                .andExpect(jsonPath("$.goal").doesNotExist())
                .andExpect(jsonPath("$.monthlyBudget").value(300000))
                .andExpect(jsonPath("$.readjustLimit").value(1));
    }

    private ResultActions call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request) throws Exception {
        return mvc.perform(request.header("Authorization", "Bearer " + token));
    }

    private ResultActions call(org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder request, String body) throws Exception {
        return call(request.contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String url(Store s) {
        return "/api/stores/" + s.getId() + "/coupons/settings";
    }

    private static Map<String, String> range(String start, String end) {
        return Map.of("start", start, "end", end);
    }

    private static String body(String goal, Object budget, List<Long> menuIds, List<Map<String, String>> hours, int limit) {
        return JSON.writeValueAsString(Map.of("goal", goal, "monthlyBudget", budget, "excludedMenuIds", menuIds,
                "excludedHours", hours, "readjustLimit", limit));
    }
}
