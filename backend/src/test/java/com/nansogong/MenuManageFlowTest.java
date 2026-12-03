package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuPriceHistoryRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.MenuService;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.Set;
import java.util.List;
import java.util.Map;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.empty;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 메뉴 관리 확장 흐름 (UF-15): 카테고리 등록 → 시즌 · 사이즈 · 온도로 메뉴 등록 → 가격 변경 기록 → 삭제 · 복구.
 * HTTP 요청 → 검증 → 저장 → 응답까지 실제 DB(Testcontainers)로 따라간다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuManageFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;
    @Autowired MenuPriceHistoryRepository priceHistoryRepository;
    @Autowired MenuService menuService;
    @Autowired JsonMapper jsonMapper;
    @Autowired JdbcTemplate jdbc;

    MockMvc mvc;
    Long memberId, storeId;
    String base;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = storeRepository.save(Store.create(memberId, "%09d7".formatted(memberId), "관리카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        base = "/api/stores/" + storeId + "/menus";
    }

    @Test
    void 카테고리를_등록하면_목록에_나오고_메뉴가_쓰는_미등록_이름도_함께_나온다() throws Exception {
        menuRepository.save(Menu.create(storeId, "POS 메뉴", "포스분류", new BigDecimal("3000"), MenuSource.POS));

        send(post(base + "/categories"), "{\"name\":\" 시즌 \",\"group\":\"DRINK\",\"seasonal\":true}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.id").value(notNullValue()))
                .andExpect(jsonPath("$.name").value("시즌"))
                .andExpect(jsonPath("$.group").value("DRINK"))
                .andExpect(jsonPath("$.seasonal").value(true));
        send(post(base + "/categories"), "{\"name\":\"디저트\",\"group\":\"FOOD\"}")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.seasonal").value(false));

        send(get(base + "/categories"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].name").value(contains("시즌", "디저트", "포스분류")))
                .andExpect(jsonPath("$[2].id").value(nullValue()))
                .andExpect(jsonPath("$[2].group").value(nullValue()));
    }

    @Test
    void 카테고리_이름이_겹치거나_전체거나_분류가_없으면_거절한다() throws Exception {
        send(post(base + "/categories"), "{\"name\":\"Smoothie\",\"group\":\"DRINK\"}").andExpect(status().isCreated());
        send(post(base + "/categories"), "{\"name\":\"smoothie\",\"group\":\"FOOD\"}").andExpect(status().isConflict());   // 대소문자 무시
        send(post(base + "/categories"), "{\"name\":\"전체\",\"group\":\"FOOD\"}").andExpect(status().isBadRequest());
        send(post(base + "/categories"), "{\"name\":\"빵\"}").andExpect(status().isBadRequest());                          // group 없음
        send(post(base + "/categories"), "{\"name\":\"빵\",\"group\":\"SNACK\"}").andExpect(status().isBadRequest());
        send(post(base + "/categories"), "{\"name\":\"" + "가".repeat(21) + "\",\"group\":\"FOOD\"}").andExpect(status().isBadRequest());
        send(get(base + "/categories"), null).andExpect(jsonPath("$", hasSize(1)));
    }

    @Test
    void 시즌_카테고리_메뉴는_판매_기간이_필요하고_다른_카테고리는_정할_수_없다() throws Exception {
        send(post(base + "/categories"), "{\"name\":\"시즌\",\"group\":\"DRINK\",\"seasonal\":true}").andExpect(status().isCreated());

        send(post(base), "{\"name\":\"딸기라떼\",\"category\":\"시즌\",\"price\":6000}")
                .andExpect(status().isBadRequest());                                                    // 기간 없음
        send(post(base), "{\"name\":\"딸기라떼\",\"category\":\"시즌\",\"price\":6000,\"seasonStartMonth\":12}")
                .andExpect(status().isBadRequest());                                                    // 종료 월 없음
        send(post(base), "{\"name\":\"딸기라떼\",\"category\":\"시즌\",\"price\":6000,\"seasonStartMonth\":12,\"seasonEndMonth\":13}")
                .andExpect(status().isBadRequest());                                                    // 13월
        send(post(base), "{\"name\":\"아메리카노\",\"category\":\"커피\",\"price\":4500,\"seasonStartMonth\":6,\"seasonEndMonth\":8}")
                .andExpect(status().isBadRequest());                                                    // 시즌 카테고리가 아님

        send(post(base), """
                {"name":" 딸기라떼 ","category":"시즌","price":6000,"seasonStartMonth":12,"seasonEndMonth":4,
                 "sizes":["REGULAR","LARGE","REGULAR"],"temperatures":["ICE"]}""")
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.name").value("딸기라떼"))
                .andExpect(jsonPath("$.source").value("MANUAL"))
                .andExpect(jsonPath("$.seasonStartMonth").value(12))
                .andExpect(jsonPath("$.seasonEndMonth").value(4))
                .andExpect(jsonPath("$.sizes").value(contains("REGULAR", "LARGE")))                   // 같은 값은 한 번만
                .andExpect(jsonPath("$.temperatures").value(contains("ICE")))
                .andExpect(jsonPath("$.deletedAt").value(nullValue()))
                .andExpect(jsonPath("$.createdAt").value(notNullValue()))
                .andExpect(jsonPath("$.priceHistory").value(empty()));
        send(post(base), "{\"name\":\"라떼\",\"price\":5000,\"sizes\":[\"VENTI\"]}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void 하루_예상_판매량을_넣고_고치고_비울_수_있다() throws Exception {
        // 신메뉴는 판매 기록이 없어 수요 예측이 없다: 재고 부족 기준이 이 값으로 그 메뉴 몫을 채운다 (#327 후속)
        long menuId = createMenu("{\"name\":\"밤라떼\",\"category\":\"커피\",\"price\":5500,\"expectedDailySales\":15}");
        send(get(base + "/" + menuId), null).andExpect(jsonPath("$.expectedDailySales").value(15));
        assertThat(menuService.expectedDailySalesOf(storeId, List.of(menuId, 999999999L))).isEqualTo(Map.of(menuId, 15));

        send(put(base + "/" + menuId), "{\"name\":\"밤라떼\",\"category\":\"커피\",\"price\":5500,\"expectedDailySales\":20}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.expectedDailySales").value(20));
        // 수정은 통째로: 보내지 않으면 지운다
        send(put(base + "/" + menuId), "{\"name\":\"밤라떼\",\"category\":\"커피\",\"price\":5500}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.expectedDailySales").value(nullValue()));
        assertThat(menuService.expectedDailySalesOf(storeId, List.of(menuId))).isEmpty();

        send(put(base + "/" + menuId), "{\"name\":\"밤라떼\",\"category\":\"커피\",\"price\":5500,\"expectedDailySales\":0}")
                .andExpect(status().isBadRequest());
        send(post(base), "{\"name\":\"밤라떼2\",\"category\":\"커피\",\"price\":5500,\"expectedDailySales\":100001}")
                .andExpect(status().isBadRequest());
        // 다른 매장 메뉴는 빠진다
        assertThat(menuService.expectedDailySalesOf(storeId + 100000, List.of(menuId))).isEmpty();
    }

    @Test
    void 판매가를_바꾸면_가격_변경_기록이_남는다() throws Exception {
        long menuId = createMenu("{\"name\":\"아메리카노\",\"category\":\"커피\",\"price\":4000,\"temperatures\":[\"HOT\",\"ICE\"]}");

        send(put(base + "/" + menuId), "{\"name\":\"아메리카노\",\"category\":\"커피\",\"price\":4000}")   // 가격 그대로 → 기록 없음
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.temperatures").value(empty()))                                 // 수정은 통째로
                .andExpect(jsonPath("$.priceHistory").value(empty()));
        send(put(base + "/" + menuId), "{\"name\":\"아메리카노\",\"category\":\"커피\",\"price\":4500}").andExpect(status().isOk());
        send(put(base + "/" + menuId), "{\"name\":\"아메리카노\",\"category\":\"커피\",\"price\":4800.00}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.priceHistory", hasSize(2)))
                .andExpect(jsonPath("$.priceHistory[0].beforePrice").value(4500))                    // 최근 것부터
                .andExpect(jsonPath("$.priceHistory[0].afterPrice").value(4800))
                .andExpect(jsonPath("$.priceHistory[1].beforePrice").value(4000));

        send(get(base), null)
                .andExpect(jsonPath("$[0].priceHistory", hasSize(2)));
    }

    @Test
    void 삭제한_메뉴는_목록에_남고_고칠_수_없으며_복구하면_다시_고칠_수_있다() throws Exception {
        long menuId = createMenu("{\"name\":\"바닐라라떼\",\"category\":\"커피\",\"price\":5500}");
        long optionId = jsonMapper.readTree(send(post(base + "/" + menuId + "/options"), "{\"name\":\"샷 추가\",\"price\":500}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString()).get("id").asLong();

        send(delete(base + "/" + menuId), null).andExpect(status().isNoContent());
        send(delete(base + "/" + menuId), null).andExpect(status().isNoContent());                    // 다시 지워도 그대로
        send(get(base), null)
                .andExpect(jsonPath("$[0].id").value(menuId))
                .andExpect(jsonPath("$[0].deletedAt").value(notNullValue()))
                .andExpect(jsonPath("$[0].saleStatus").value("ON_SALE"));                            // 판매 상태는 그대로 둔다

        send(put(base + "/" + menuId), "{\"name\":\"바뀜\",\"price\":6000}")
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("CONFLICT"))
                .andExpect(jsonPath("$.message").value("삭제된 메뉴예요. 메뉴 기록에서 먼저 복구해 주세요"));
        send(patch(base + "/" + menuId + "/sale-status"), "{\"saleStatus\":\"SOLD_OUT\"}").andExpect(status().isConflict());
        send(patch(base + "/" + optionId + "/sale-status"), "{\"saleStatus\":\"INACTIVE\"}").andExpect(status().isConflict());
        send(post(base + "/" + menuId + "/options"), "{\"name\":\"시럽\",\"price\":0}").andExpect(status().isConflict());
        send(put(base + "/" + menuId + "/options/" + optionId), "{\"name\":\"샷\",\"price\":0}").andExpect(status().isConflict());
        send(put(base + "/" + menuId + "/recipe"), "{\"items\":[{\"itemId\":1,\"quantity\":1}]}").andExpect(status().isConflict());
        send(post(base + "/" + menuId + "/recipe-drafts"), null).andExpect(status().isConflict());
        assertThat(priceHistoryRepository.findByMenuIdInOrderByChangedAtDescIdDesc(Set.of(menuId))).isEmpty();
        assertThat(menuService.findPosTargets(storeId, Set.of(menuId, optionId)).values())
                .allMatch(target -> target.deleted());                                               // POS 연결도 새로 하지 못한다

        send(post(base + "/" + menuId + "/restore"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.deletedAt").value(nullValue()))
                .andExpect(jsonPath("$.options[0].id").value(optionId));
        send(put(base + "/" + menuId), "{\"name\":\"바닐라라떼\",\"price\":6000}").andExpect(status().isOk());
        send(patch(base + "/" + optionId + "/sale-status"), "{\"saleStatus\":\"INACTIVE\"}").andExpect(status().isOk());
    }

    @Test
    void 목록과_상세에_지금_레시피가_있는지_나온다() throws Exception {
        long menuId = createMenu("{\"name\":\"아메리카노\",\"category\":\"커피\",\"price\":4000}");
        send(get(base), null).andExpect(jsonPath("$[0].hasRecipe").value(false));          // 레시피가 없으면 판매해도 차감되지 않는다
        Long beanId = jdbc.queryForObject("INSERT INTO item (store_id, name, item_type, unit) VALUES (?, '원두', 'INGREDIENT', 'G') RETURNING item_id",
                Long.class, storeId);
        send(put(base + "/" + menuId + "/recipe"), "{\"items\":[{\"itemId\":%d,\"quantity\":18}]}".formatted(beanId))
                .andExpect(status().isOk());
        send(get(base), null).andExpect(jsonPath("$[0].hasRecipe").value(true));
        send(get(base + "/" + menuId), null).andExpect(jsonPath("$.hasRecipe").value(true));
    }

    @Test
    void 옵션은_삭제_복구_주소로_바꿀_수_없다() throws Exception {
        long menuId = createMenu("{\"name\":\"라떼\",\"price\":5000}");
        long optionId = jsonMapper.readTree(send(post(base + "/" + menuId + "/options"), "{\"name\":\"오트밀크\",\"price\":500}")
                .andReturn().getResponse().getContentAsString()).get("id").asLong();
        send(delete(base + "/" + optionId), null).andExpect(status().isBadRequest());
        send(post(base + "/" + optionId + "/restore"), null).andExpect(status().isBadRequest());
        assertThat(menuRepository.findById(optionId).orElseThrow().isDeleted()).isFalse();
    }

    @Test
    void 남의_매장이면_403이고_바뀌지_않는다() throws Exception {
        long menuId = createMenu("{\"name\":\"라떼\",\"price\":5000}");
        Long intruder = newMember();
        sendAs(intruder, get(base + "/categories"), null).andExpect(status().isForbidden());
        sendAs(intruder, post(base + "/categories"), "{\"name\":\"몰래\",\"group\":\"FOOD\"}").andExpect(status().isForbidden());
        sendAs(intruder, delete(base + "/" + menuId), null).andExpect(status().isForbidden());
        sendAs(intruder, post(base + "/" + menuId + "/restore"), null).andExpect(status().isForbidden());
        assertThat(menuRepository.findById(menuId).orElseThrow().isDeleted()).isFalse();
        send(get(base + "/categories"), null).andExpect(jsonPath("$").value(empty()));
    }

    // ---- 도우미 ----

    private long createMenu(String body) throws Exception {
        JsonNode node = jsonMapper.readTree(send(post(base), body).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString());
        return node.get("id").asLong();
    }

    private ResultActions send(MockHttpServletRequestBuilder request, String body) throws Exception {
        return sendAs(memberId, request, body);
    }

    private ResultActions sendAs(Long asMemberId, MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(asMemberId)))));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("m" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }
}
