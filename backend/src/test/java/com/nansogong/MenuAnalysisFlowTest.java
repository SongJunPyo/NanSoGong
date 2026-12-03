package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuCategory;
import com.nansogong.model.MenuGroup;
import com.nansogong.model.MenuSaleStatus;
import com.nansogong.model.MenuSource;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuCategoryRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.sql.Date;
import java.sql.Timestamp;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.everyItem;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 인기 · 부진 메뉴 분석 (#116) 흐름 테스트: 판매(SQL) → POS 코드 → 지금 기본 메뉴 연결 → 순위 · 증감 · 인기 · 부진.
 *
 * 기준 기간 11-18 ~ 11-24, 비교 기간 11-11 ~ 11-17. POS 는 11-30 까지 받았고 첫 판매는 11-11 → 두 기간 모두 받음.
 *   아메리카노 (커피): POS1 M001 + POS2 A1 둘 다 연결. 기준 5 + 3 = 8잔 (36000) / 비교 4잔 → +100%
 *   라떼 (커피):       M002. 기준 4잔 중 1 취소 → 3잔 (15000) / 비교 6잔 → −50%
 *   크로플 (디저트):   M003. 기준 2개 할인 600 (9000) / 비교 3개 → −33.3%
 *   신메뉴 (커피):     M006. 기준 3잔 (18000) / 비교 없음 → NO_PREVIOUS_SALES
 *                      (첫 판매 11-22 는 판매 기록 첫 14일(11-11 ~ 11-24) 안이라 출시일로 보지 않는다 → RECENTLY_LAUNCHED 아님)
 *   녹차 (음료):       판매 없음 → 0
 *   단종 (커피, 비활성): 판매 없음 → 행에 없음
 *   M004 쇼핑백: 제외(EXCLUDED) 10개 1000 / M005 시즌 음료: 연결 행 없음(미연결) 1잔 5500
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuAnalysisFlowTest {

    private static final ZoneId KST = ZoneId.of("Asia/Seoul");

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired PosMenuMappingRepository mappingRepository;
    @Autowired MenuCategoryRepository categoryRepository;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId, pos1, pos2, americanoId, latteId, croffleId, newMenuId, greenTeaId, retiredId;
    String url;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        storeId = storeRepository.save(Store.create(memberId, "%09d5".formatted(memberId), "분석카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        url = "/api/stores/" + storeId + "/menus/analysis";
        pos1 = newPos(storeId, "2026-11-30T23:00:00+09:00");
        pos2 = newPos(storeId, "2026-11-30T23:00:00+09:00");

        americanoId = menu("아메리카노", "커피");
        latteId = menu("라떼", "커피");
        croffleId = menu("크로플", "디저트");
        newMenuId = menu("신메뉴", "커피");
        greenTeaId = menu("녹차", "음료");
        retiredId = menu("단종", "커피");
        menuRepository.findById(retiredId).orElseThrow().changeSaleStatus(MenuSaleStatus.INACTIVE);

        map(pos1, "M001", americanoId);
        map(pos2, "A1", americanoId);
        map(pos1, "M002", latteId);
        map(pos1, "M003", croffleId);
        map(pos1, "M006", newMenuId);
        PosMenuMapping bag = PosMenuMapping.unmapped(storeId, pos1, "M004", "", "쇼핑백");
        bag.exclude();
        mappingRepository.save(bag);

        // 비교 기간 11-11 ~ 11-17
        sale(pos1, "P1", "2026-11-11T10:00:00+09:00", "M001", "아메리카노", 4500, 4, 0, 0);
        sale(pos1, "P2", "2026-11-12T10:00:00+09:00", "M002", "카페라떼", 5000, 6, 0, 0);
        sale(pos1, "P3", "2026-11-13T10:00:00+09:00", "M003", "크로플", 4800, 3, 0, 0);
        // 기준 기간 11-18 ~ 11-24
        sale(pos1, "C1", "2026-11-18T10:00:00+09:00", "M001", "아메리카노", 4500, 5, 0, 0);
        sale(pos2, "C2", "2026-11-19T10:00:00+09:00", "A1", "Americano", 4500, 3, 0, 0);
        sale(pos1, "C3", "2026-11-20T10:00:00+09:00", "M002", "카페라떼", 5000, 4, 1, 0);
        sale(pos1, "C4", "2026-11-21T10:00:00+09:00", "M003", "크로플", 4800, 2, 0, 600);
        sale(pos1, "C5", "2026-11-22T10:00:00+09:00", "M006", "신메뉴", 6000, 3, 0, 0);
        sale(pos1, "C6", "2026-11-23T10:00:00+09:00", "M004", "쇼핑백", 100, 10, 0, 0);
        sale(pos1, "C7", "2026-11-24T23:50:00+09:00", "M005", "시즌 음료", 5500, 1, 0, 0);   // 자정 직전 → 11-24
    }

    @Test
    void 메뉴별_순위_판매량_매출_증감과_인기_부진() throws Exception {
        analyze("2026-11-18", "2026-11-24")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previousFrom").value("2026-11-11"))
                .andExpect(jsonPath("$.previousTo").value("2026-11-17"))
                .andExpect(jsonPath("$.received").value(true))
                .andExpect(jsonPath("$.previousReceived").value(true))
                .andExpect(jsonPath("$.totalQuantity").value(16))
                .andExpect(jsonPath("$.totalRevenue").value(78000))
                // 판매량 → 매출 순. 신메뉴 · 라떼는 3잔으로 같은 순위 2 (매출이 큰 신메뉴가 앞)
                .andExpect(jsonPath("$.menus[*].name").value(contains("아메리카노", "신메뉴", "라떼", "크로플", "녹차")))
                .andExpect(jsonPath("$.menus[*].rank").value(contains(1, 2, 2, 4, 5)))
                .andExpect(jsonPath("$.menus[0].quantity").value(8))                    // POS 두 곳 합침
                .andExpect(jsonPath("$.menus[0].revenue").value(36000))
                .andExpect(jsonPath("$.menus[0].previousQuantity").value(4))
                .andExpect(jsonPath("$.menus[0].changeRate").value(100.0))
                .andExpect(jsonPath("$.menus[0].revenueShare").value(46.2))
                .andExpect(jsonPath("$.menus[2].quantity").value(3))                    // 4잔 중 1 취소
                .andExpect(jsonPath("$.menus[2].revenue").value(15000))
                .andExpect(jsonPath("$.menus[2].changeRate").value(-50.0))
                .andExpect(jsonPath("$.menus[3].revenue").value(9000))                  // 할인 600
                .andExpect(jsonPath("$.menus[3].changeRate").value(-33.3))
                .andExpect(jsonPath("$.menus[1].eligible").value(false))
                .andExpect(jsonPath("$.menus[1].excludedReason").value("NO_PREVIOUS_SALES"))
                .andExpect(jsonPath("$.menus[1].changeRate").value(nullValue()))
                .andExpect(jsonPath("$.menus[1].firstSoldDate").value("2026-11-22"))
                .andExpect(jsonPath("$.menus[0].firstSoldDate").value("2026-11-11"))      // 두 코드 중 이른 날 (A1 은 11-19)
                .andExpect(jsonPath("$.menus[4].firstSoldDate").value(nullValue()))       // 판매 기록 없음
                .andExpect(jsonPath("$.menus[4].quantity").value(0))
                .andExpect(jsonPath("$.menus[4].excludedReason").value("NO_PREVIOUS_SALES"))
                .andExpect(jsonPath("$.popular[*].name").value(contains("아메리카노", "라떼", "크로플")))
                .andExpect(jsonPath("$.poor[*].name").value(contains("라떼", "크로플")))
                .andExpect(jsonPath("$.unlinked[*].posMenuCode").value(contains("M004", "M005")))
                .andExpect(jsonPath("$.unlinked[0].status").value("EXCLUDED"))
                .andExpect(jsonPath("$.unlinked[0].quantity").value(10))
                .andExpect(jsonPath("$.unlinked[1].status").value("UNMAPPED"))
                .andExpect(jsonPath("$.unlinked[1].posName").value("시즌 음료"))
                .andExpect(jsonPath("$.unlinked[1].revenue").value(5500));
    }

    /**
     * 출시 직후 (#311). 판매 기록은 11-11 부터라 11-25 이후 첫 판매만 출시일로 본다.
     *   말차 (커피): M007. 11-20 판매는 모두 취소(판매 아님) → 첫 판매 11-25. 12-08 · 12-09 · 12-10 에 1잔씩
     *   12-09 하루 분석 → 비교 12-08 < 11-25 + 14일(12-09) → RECENTLY_LAUNCHED / 12-10 하루 분석 → 비교 12-09 → 대상
     */
    @Test
    void 비교_기간이_첫_판매_후_14일_안에_걸리면_출시_직후로_대상이_아니다() throws Exception {
        jdbc.update("UPDATE integration SET last_synced_at = ? WHERE integration_id IN (?, ?)",
                Timestamp.from(OffsetDateTime.parse("2026-12-31T23:00:00+09:00").toInstant()), pos1, pos2);
        Long matchaId = menu("말차", "커피");
        map(pos1, "M007", matchaId);
        sale(pos1, "L0", "2026-11-20T10:00:00+09:00", "M007", "말차", 6000, 1, 1, 0);   // 모두 취소
        sale(pos1, "L1", "2026-11-25T10:00:00+09:00", "M007", "말차", 6000, 2, 0, 0);
        sale(pos1, "L2", "2026-12-08T10:00:00+09:00", "M007", "말차", 6000, 1, 0, 0);
        sale(pos1, "L3", "2026-12-09T10:00:00+09:00", "M007", "말차", 6000, 1, 0, 0);
        sale(pos1, "L4", "2026-12-10T10:00:00+09:00", "M007", "말차", 6000, 1, 0, 0);

        analyze("2026-12-09", "2026-12-09")
                .andExpect(jsonPath("$.menus[?(@.name == '말차')].firstSoldDate").value(contains("2026-11-25")))
                .andExpect(jsonPath("$.menus[?(@.name == '말차')].eligible").value(contains(false)))
                .andExpect(jsonPath("$.menus[?(@.name == '말차')].excludedReason").value(contains("RECENTLY_LAUNCHED")))
                .andExpect(jsonPath("$.popular").value(empty()));
        analyze("2026-12-10", "2026-12-10")
                .andExpect(jsonPath("$.menus[?(@.name == '말차')].eligible").value(contains(true)))
                .andExpect(jsonPath("$.popular[*].name").value(contains("말차")));

        // 지금 연결 기준: M007 을 라떼에 연결하면 라떼의 첫 판매일은 두 코드 중 이른 11-12 → 출시 직후가 아니다
        mappingRepository.findByIntegrationIdAndPosMenuCodeAndPosOptionCode(pos1, "M007", "").orElseThrow().mapTo(latteId);
        mappingRepository.flush();
        analyze("2026-12-09", "2026-12-09")
                .andExpect(jsonPath("$.menus[?(@.name == '라떼')].firstSoldDate").value(contains("2026-11-12")))
                .andExpect(jsonPath("$.menus[?(@.name == '라떼')].eligible").value(contains(true)))
                .andExpect(jsonPath("$.menus[?(@.name == '말차')].firstSoldDate").value(contains(nullValue())));
    }

    @Test
    void 연결을_바꾸면_지난_판매도_새_메뉴로_센다() throws Exception {
        PosMenuMapping croffle = mappingRepository.findByIntegrationIdAndPosMenuCodeAndPosOptionCode(pos1, "M003", "").orElseThrow();
        croffle.mapTo(latteId);   // 판매 줄의 menu_id 가 아니라 지금 연결로 센다
        mappingRepository.flush();
        analyze("2026-11-18", "2026-11-24")
                .andExpect(jsonPath("$.menus[?(@.name == '라떼')].quantity").value(contains(5)))
                .andExpect(jsonPath("$.menus[?(@.name == '라떼')].previousQuantity").value(contains(9)))
                .andExpect(jsonPath("$.menus[?(@.name == '크로플')].quantity").value(contains(0)));
    }

    @Test
    void 분류로_거르면_합계_비중도_그_메뉴들_기준이고_미연결은_빠진다() throws Exception {
        analyze("2026-11-18", "2026-11-24", "커피")
                .andExpect(jsonPath("$.menus[*].name").value(contains("아메리카노", "신메뉴", "라떼")))
                .andExpect(jsonPath("$.totalRevenue").value(69000))
                .andExpect(jsonPath("$.menus[0].revenueShare").value(52.2))
                .andExpect(jsonPath("$.unlinked").value(empty()));
    }

    @Test
    void 카테고리는_대소문자를_구분하지_않고_거른다() throws Exception {
        menuRepository.findById(croffleId).orElseThrow().update("크로플", "Dessert", new BigDecimal("5000"), null);
        menuRepository.flush();
        analyze("2026-11-18", "2026-11-24", "dessert")
                .andExpect(jsonPath("$.menus[*].name").value(contains("크로플")));
    }

    @Test
    void 판매_중지_메뉴는_판매가_있으면_보이지만_인기_부진_대상이_아니다() throws Exception {
        menuRepository.findById(croffleId).orElseThrow().changeSaleStatus(MenuSaleStatus.INACTIVE);
        menuRepository.flush();
        analyze("2026-11-18", "2026-11-24")
                .andExpect(jsonPath("$.menus[?(@.name == '크로플')].excludedReason").value(contains("NOT_ON_SALE")))
                .andExpect(jsonPath("$.poor[*].name").value(contains("라떼")))
                .andExpect(jsonPath("$.menus[?(@.name == '단종')]").value(empty()));
    }

    @Test
    void 상위_분류로_거르면_등록한_카테고리의_메뉴만_보이고_미연결은_빠진다() throws Exception {
        categoryRepository.save(MenuCategory.create(storeId, "커피", MenuGroup.DRINK, false));
        categoryRepository.save(MenuCategory.create(storeId, "디저트", MenuGroup.FOOD, false));
        // '음료'(녹차) 는 등록하지 않았다 → 분류로 거르면 어느 쪽에도 없다
        analyzeGroup("FOOD")
                .andExpect(jsonPath("$.menus[*].name").value(contains("크로플")))
                .andExpect(jsonPath("$.totalRevenue").value(9000))
                .andExpect(jsonPath("$.unlinked").value(empty()));
        analyzeGroup("DRINK")
                .andExpect(jsonPath("$.menus[*].name").value(contains("아메리카노", "신메뉴", "라떼")));
        analyzeGroup("SNACK")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void 삭제된_메뉴는_판매가_있을_때만_보이고_대상이_아니다() throws Exception {
        menuRepository.findById(croffleId).orElseThrow().delete(java.time.Instant.now());
        menuRepository.findById(greenTeaId).orElseThrow().delete(java.time.Instant.now());   // 판매 없음 → 행에 없음
        menuRepository.flush();
        analyze("2026-11-18", "2026-11-24")
                .andExpect(jsonPath("$.menus[?(@.name == '크로플')].excludedReason").value(contains("DELETED")))
                .andExpect(jsonPath("$.menus[?(@.name == '녹차')]").value(empty()))
                .andExpect(jsonPath("$.poor[*].name").value(contains("라떼")));
    }

    @Test
    void 기간이_시즌_판매_기간_밖에_걸치면_시즌_외로_대상이_아니다() throws Exception {
        menuRepository.findById(latteId).orElseThrow().changeSeason(12, 2);    // 11월은 판매 기간 밖
        menuRepository.findById(croffleId).orElseThrow().changeSeason(11, 3);  // 11월은 판매 기간 안 (해를 넘김)
        menuRepository.flush();
        analyze("2026-11-18", "2026-11-24")
                .andExpect(jsonPath("$.menus[?(@.name == '라떼')].excludedReason").value(contains("OFF_SEASON")))
                .andExpect(jsonPath("$.menus[?(@.name == '크로플')].eligible").value(contains(true)))
                .andExpect(jsonPath("$.poor[*].name").value(contains("크로플")));
    }

    @Test
    void 받지_못한_기간은_null_일부만_받았으면_대상에서_뺀다() throws Exception {
        // 첫 판매(11-11) 전: 받은 날이 없다 → 판매량 · 매출 null, 순위 없음
        analyze("2026-10-01", "2026-10-07")
                .andExpect(jsonPath("$.received").value(false))
                .andExpect(jsonPath("$.totalQuantity").value(nullValue()))
                .andExpect(jsonPath("$.menus[0].quantity").value(nullValue()))
                .andExpect(jsonPath("$.menus[0].rank").value(nullValue()))
                .andExpect(jsonPath("$.popular").value(empty()));
        // 11-11 ~ 11-17 기준이면 비교 기간 11-04 ~ 11-10 은 받지 못함 → 판매량은 보이지만 모두 NOT_RECEIVED
        analyze("2026-11-11", "2026-11-17")
                .andExpect(jsonPath("$.received").value(true))
                .andExpect(jsonPath("$.previousReceived").value(false))
                .andExpect(jsonPath("$.menus[0].quantity").value(6))
                .andExpect(jsonPath("$.menus[0].previousQuantity").value(nullValue()))
                .andExpect(jsonPath("$.menus[0].excludedReason").value("NOT_RECEIVED"))
                .andExpect(jsonPath("$.popular").value(empty()));
        // 11-14 ~ 11-20 기준이면 비교 기간 11-07 ~ 11-13 중 11-11 부터만 받음 → 판매량은 보이지만 증감률은 계산하지 않는다
        //   (아메리카노 비교 4잔 · 기준 8잔이라 계산하면 +100% 로 보인다)
        analyze("2026-11-14", "2026-11-20")
                .andExpect(jsonPath("$.received").value(true))
                .andExpect(jsonPath("$.previousReceived").value(false))
                .andExpect(jsonPath("$.menus[0].name").value("아메리카노"))
                .andExpect(jsonPath("$.menus[0].quantity").value(8))
                .andExpect(jsonPath("$.menus[0].previousQuantity").value(4))
                .andExpect(jsonPath("$.menus[0].changeRate").value(nullValue()))
                .andExpect(jsonPath("$.menus[*].changeRate").value(everyItem(nullValue())))
                .andExpect(jsonPath("$.menus[0].excludedReason").value("NOT_RECEIVED"))
                .andExpect(jsonPath("$.poor").value(empty()));
    }

    @Test
    void 남의_매장_403_잘못된_기간_400() throws Exception {
        Long other = memberRepository.save(Member.create("a" + UUID.randomUUID().toString().substring(0, 20), "hash", "옆", "010-0000-0001")).getId();
        mvc.perform(get(url).param("from", "2026-11-18").param("to", "2026-11-24").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(status().isForbidden());
        mvc.perform(get(url).param("from", "2026-11-18").param("to", "2026-11-24").with(jwt().jwt(j -> j.subject(String.valueOf(other)))))
                .andExpect(jsonPath("$.code").value("FORBIDDEN"))
                .andExpect(jsonPath("$.message").isNotEmpty());
        analyze("2026-11-24", "2026-11-18")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_PERIOD"))
                .andExpect(jsonPath("$.message").value("시작일이 종료일보다 늦어요. 기간을 다시 골라 주세요"));
        analyze("2025-01-01", "2026-01-02")                                       // 367일
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("PERIOD_TOO_LONG"))
                .andExpect(jsonPath("$.message").value("분석 기간은 366일까지 고를 수 있어요"));
        analyze("2026-11-18", "abc")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").isNotEmpty());
        mvc.perform(get(url).param("from", "2026-11-18").with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))))   // to 없음
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
        analyze("2025-01-01", "2025-12-31").andExpect(status().isOk());             // 365일
        mvc.perform(get(url).param("from", "2026-11-18").param("to", "2026-11-24")).andExpect(status().isUnauthorized());
    }

    // ---- 도우미 ----

    private ResultActions analyzeGroup(String group) throws Exception {
        return mvc.perform(get(url).param("from", "2026-11-18").param("to", "2026-11-24").param("group", group)
                .with(jwt().jwt(j -> j.subject(String.valueOf(memberId)))));
    }

    private ResultActions analyze(String from, String to) throws Exception {
        return analyze(from, to, null);
    }

    private ResultActions analyze(String from, String to, String category) throws Exception {
        var request = get(url).param("from", from).param("to", to).with(jwt().jwt(j -> j.subject(String.valueOf(memberId))));
        if (category != null) {
            request.param("category", category);
        }
        return mvc.perform(request);
    }

    private Long menu(String name, String category) {
        return menuRepository.save(Menu.create(storeId, name, category, new BigDecimal("5000"), MenuSource.POS)).getId();
    }

    private void map(Long integrationId, String code, Long menuId) {
        PosMenuMapping m = PosMenuMapping.unmapped(storeId, integrationId, code, "", code);
        m.mapTo(menuId);
        mappingRepository.save(m);
    }

    /** 주문 1건 · 줄 1개. 영업일은 주문 시각의 한국 날짜. 줄 금액 = 단가 × 수량 − 할인 */
    private void sale(Long integrationId, String externalId, String orderedAt, String code, String name,
                      int unitPrice, int quantity, int canceled, int discount) {
        OffsetDateTime ordered = OffsetDateTime.parse(orderedAt);
        BigDecimal amount = BigDecimal.valueOf((long) unitPrice * quantity - discount);
        Long orderId = jdbc.queryForObject("""
                INSERT INTO sales_order (store_id, integration_id, external_order_id, ordered_at, business_date, total_amount,
                                         discount_amount, status, received_at, raw_payload)
                VALUES (?, ?, ?, ?, ?, ?, ?, 'COMPLETED', ?, '{}'::jsonb) RETURNING sales_order_id
                """, Long.class, storeId, integrationId, externalId, Timestamp.from(ordered.toInstant()),
                Date.valueOf(ordered.atZoneSameInstant(KST).toLocalDate()), amount, BigDecimal.valueOf(discount),
                Timestamp.from(ordered.toInstant()));
        jdbc.update("""
                INSERT INTO sales_order_item (store_id, sales_order_id, line_no, pos_menu_code, menu_name, quantity, canceled_quantity,
                                              unit_price, discount_amount, amount)
                VALUES (?, ?, 1, ?, ?, ?, ?, ?, ?, ?)
                """, storeId, orderId, code, name, quantity, canceled, BigDecimal.valueOf(unitPrice), BigDecimal.valueOf(discount), amount);
    }

    private Long newPos(Long store, String lastSyncedAt) {
        return jdbc.queryForObject("""
                INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at, last_synced_at)
                VALUES (?, 'TOSS_PLACE', 'CONNECTED', ?, 'test/ref', ?, ?) RETURNING integration_id
                """, Long.class, store, "TP-" + UUID.randomUUID(),
                Timestamp.from(OffsetDateTime.parse("2026-01-01T00:00:00+09:00").toInstant()),
                Timestamp.from(OffsetDateTime.parse(lastSyncedAt).toInstant()));
    }
}
