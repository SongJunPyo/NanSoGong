package com.nansogong;

import com.nansogong.dto.PosIntegrationRef;
import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import com.nansogong.service.IntegrationService;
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
import tools.jackson.databind.json.JsonMapper;

import java.time.LocalDate;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicLong;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 토스 POS 연결 · 해제 흐름 (#351): 토스 매장 확인 → 저장 · 연결 이벤트 → 커밋 뒤 POS 메뉴 불러오기, 실패 시 저장 안 함, 중복 409, 해제 · 다시 연결.
 * 토스는 가짜 HTTP 서버(FakeTossPlace): 매장 조회와 카탈로그 (커밋된 목업 상품 5개 · 옵션 선택지 3개 = 8행).
 * 연결 이벤트가 커밋 뒤에 돌아서 @Transactional 없이 커밋한다. 테스트마다 다른 merchantId 를 쓴다.
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
class IntegrationTossPlaceConnectFlowTest {

    private static final FakeTossPlace TOSS = new FakeTossPlace();
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final int MOCK_ROWS = 8;
    /** 테스트 사이에 겹치지 않는 merchantId (403 · 404 · 500 은 가짜 서버의 실패 번호) */
    private static final AtomicLong MERCHANT = new AtomicLong(System.currentTimeMillis() % 1_000_000_000L * 1000);

    @DynamicPropertySource
    static void properties(DynamicPropertyRegistry registry) {
        TOSS.register(registry);
    }

    @AfterAll
    static void stop() {
        TOSS.stop();
    }

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationService integrationService;
    @Autowired JdbcTemplate jdbc;

    MockMvc mockMvc;
    Long memberId, storeId;

    @BeforeEach
    void setUp() {
        TOSS.reset();
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = newStore(memberId);
    }

    @Test
    void 연결하면_토스에서_가맹점을_확인하고_저장한_뒤_POS_메뉴를_불러온다() throws Exception {
        String merchantId = nextMerchant();

        String body = connect(storeId, memberId, merchantId).andExpect(status().isCreated())
                .andExpect(jsonPath("$.provider").value("TOSS_PLACE"))
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.externalStoreId").value(merchantId))
                .andExpect(jsonPath("$.authRef").doesNotExist())
                .andReturn().getResponse().getContentAsString(java.nio.charset.StandardCharsets.UTF_8);
        // 토스 매장 정보의 사업자번호 · 대표자 · 전화번호 · 이름은 응답에 넣지 않는다
        assertThat(body).doesNotContain("0000000000", "대표", "0200000000", "테스트 카페");
        long id = JSON.readTree(body).get("integrationId").asLong();

        assertThat(TOSS.merchantCalls.get()).isEqualTo(1);
        assertThat(TOSS.lastAccessKey.get()).isEqualTo(FakeTossPlace.ACCESS_KEY);
        assertThat(TOSS.lastSecretKey.get()).isEqualTo(FakeTossPlace.SECRET_KEY);
        Map<String, Object> row = jdbc.queryForMap("SELECT store_id, status, external_store_id, auth_ref FROM integration WHERE integration_id = ?", id);
        assertThat(row).containsEntry("store_id", storeId).containsEntry("status", "CONNECTED")
                .containsEntry("external_store_id", merchantId).containsEntry("auth_ref", "env:TOSSPLACE_ACCESS_KEY");
        assertThat(mappingRows(id)).isEqualTo(MOCK_ROWS);   // 연결 이벤트 → 커밋 뒤 메뉴 불러오기
    }

    @Test
    void 가맹점_사업자번호가_매장과_다르면_403_이고_저장하지_않는다() throws Exception {
        String merchantId = nextMerchant();
        TOSS.businessNumbers.put(merchantId, "9999999999");

        connect(storeId, memberId, merchantId).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INTEGRATION_TOSS_NOT_OWNER"));
        assertThat(integrationCount(storeId)).isZero();

        TOSS.businessNumbers.put(merchantId, dashed(bizRegNo(storeId)));
        connect(storeId, memberId, merchantId).andExpect(status().isCreated());   // 대시가 있어도 같은 번호면 연결
    }

    @Test
    void 토스가_403_404_장애면_아무것도_저장하지_않는다() throws Exception {
        connect(storeId, memberId, "403").andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("INTEGRATION_TOSS_APP_NOT_ENABLED"))
                .andExpect(jsonPath("$.message").value("토스 POS 에서 난소공 앱 사용을 켜 주세요"));
        connect(storeId, memberId, "404").andExpect(status().isNotFound())
                .andExpect(jsonPath("$.code").value("INTEGRATION_TOSS_MERCHANT_NOT_FOUND"))
                .andExpect(jsonPath("$.message").value("가맹점 ID 를 확인해 주세요"));
        connect(storeId, memberId, "500").andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTEGRATION_TOSS_UNAVAILABLE"));

        String wrong = nextMerchant();
        TOSS.merchantBodies.put(wrong, "{\"resultType\":\"SUCCESS\",\"success\":{\"id\":1}}");   // 다른 가맹점 정보
        connect(storeId, memberId, wrong).andExpect(status().isServiceUnavailable());

        assertThat(integrationCount(storeId)).isZero();
        assertThat(TOSS.calls.get()).isZero();
    }

    @Test
    void 해제하지_않은_같은_가맹점은_이_매장이든_다른_매장이든_409_이고_토스를_부르지_않는다() throws Exception {
        String merchantId = nextMerchant();
        connect(storeId, memberId, merchantId).andExpect(status().isCreated());
        TOSS.reset();

        connect(storeId, memberId, merchantId).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("INTEGRATION_TOSS_ALREADY_CONNECTED"));
        Long otherMember = newMember();
        connect(newStore(otherMember), otherMember, merchantId).andExpect(status().isConflict());

        assertThat(TOSS.merchantCalls.get()).isZero();
        assertThat(integrationCount(storeId)).isEqualTo(1);
    }

    @Test
    void 해제하면_행은_남고_정기_불러오기에서_빠지며_다시_연결하면_같은_행을_쓴다() throws Exception {
        String merchantId = nextMerchant();
        long id = integrationId(connect(storeId, memberId, merchantId).andExpect(status().isCreated()));

        mockMvc.perform(as(post(base(storeId) + "/" + id + "/disconnect"), memberId)).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DISCONNECTED"))
                .andExpect(jsonPath("$.disconnectedAt").isNotEmpty());
        mockMvc.perform(as(post(base(storeId) + "/" + id + "/disconnect"), memberId)).andExpect(status().isOk());   // 두 번 해도 같다
        assertThat(mappingRows(id)).isEqualTo(MOCK_ROWS);   // 메뉴 연결 행은 지우지 않는다
        assertThat(integrationService.getPosIntegrationsToSync()).doesNotContain(new PosIntegrationRef(storeId, id));

        // 다른 매장은 이 매장이 해제한 가맹점을 가져갈 수 없다
        Long otherMember = newMember();
        connect(newStore(otherMember), otherMember, merchantId).andExpect(status().isConflict());

        long again = integrationId(connect(storeId, memberId, merchantId).andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("CONNECTED"))
                .andExpect(jsonPath("$.disconnectedAt").isEmpty()));
        assertThat(again).isEqualTo(id);
        assertThat(integrationCount(storeId)).isEqualTo(1);
        assertThat(integrationService.getPosIntegrationsToSync()).contains(new PosIntegrationRef(storeId, id));
    }

    @Test
    void 남의_매장은_연결도_해제도_403() throws Exception {
        long id = integrationId(connect(storeId, memberId, nextMerchant()).andExpect(status().isCreated()));
        TOSS.reset();
        Long intruder = newMember();

        connect(storeId, intruder, nextMerchant()).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
        mockMvc.perform(as(post(base(storeId) + "/" + id + "/disconnect"), intruder)).andExpect(status().isForbidden());
        // 남의 매장 연동 번호를 내 매장 주소로 보내도 해제되지 않는다
        mockMvc.perform(as(post(base(newStore(intruder)) + "/" + id + "/disconnect"), intruder)).andExpect(status().isNotFound());

        assertThat(TOSS.merchantCalls.get()).isZero();
        assertThat(jdbc.queryForObject("SELECT status FROM integration WHERE integration_id = ?", String.class, id)).isEqualTo("CONNECTED");
    }

    @Test
    void 가맹점_ID_가_숫자가_아니면_400_이고_토스를_부르지_않는다() throws Exception {
        for (String bad : new String[]{"", "abc", "012", "1".repeat(19), "12 34"}) {
            connect(storeId, memberId, bad).andExpect(status().isBadRequest());
        }
        assertThat(TOSS.merchantCalls.get()).isZero();
    }

    @Test
    void 토스_연동이_아닌_연동은_해제하지_않는다() throws Exception {
        Long bank = jdbc.queryForObject("INSERT INTO integration (store_id, provider, status, external_store_id, auth_ref, connected_at) "
                + "VALUES (?, 'OPEN_BANKING', 'CONNECTED', ?, 'test/bank', now()) RETURNING integration_id", Long.class, storeId, "OB-" + UUID.randomUUID());
        mockMvc.perform(as(post(base(storeId) + "/" + bank + "/disconnect"), memberId)).andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INTEGRATION_NOT_TOSS_PLACE"));
    }

    /** 가짜 토스 가맹점의 사업자번호를 이 매장 것으로 (테스트가 따로 정했으면 그대로) */
    private ResultActions connect(Long store, Long asMember, String merchantId) throws Exception {
        TOSS.businessNumbers.putIfAbsent(merchantId, bizRegNo(store));
        return mockMvc.perform(as(post(base(store) + "/toss-place"), asMember)
                .contentType(MediaType.APPLICATION_JSON).content("{\"merchantId\":\"" + merchantId + "\"}"));
    }

    private static long integrationId(ResultActions result) throws Exception {
        return JSON.readTree(result.andReturn().getResponse().getContentAsString()).get("integrationId").asLong();
    }

    private static String base(Long store) {
        return "/api/stores/" + store + "/integrations";
    }

    private static String nextMerchant() {
        return String.valueOf(MERCHANT.incrementAndGet());
    }

    private static MockHttpServletRequestBuilder as(MockHttpServletRequestBuilder request, Long asMemberId) {
        return request.with(jwt().jwt(j -> j.subject(String.valueOf(asMemberId))));
    }

    private Long newMember() {
        return memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
    }

    private Long newStore(Long owner) {
        return storeRepository.save(Store.create(owner, "%09d1".formatted(owner), "토스카페", "사장", LocalDate.of(2026, 1, 1))).getId();
    }

    private String bizRegNo(Long store) {
        return jdbc.queryForObject("SELECT biz_reg_no FROM store WHERE store_id = ?", String.class, store);
    }

    private static String dashed(String bizRegNo) {
        return bizRegNo.substring(0, 3) + "-" + bizRegNo.substring(3, 5) + "-" + bizRegNo.substring(5);
    }

    private int integrationCount(Long store) {
        return jdbc.queryForObject("SELECT count(*) FROM integration WHERE store_id = ?", Integer.class, store);
    }

    private int mappingRows(Long integrationId) {
        return jdbc.queryForObject("SELECT count(*) FROM pos_menu_mapping WHERE integration_id = ?", Integer.class, integrationId);
    }
}
