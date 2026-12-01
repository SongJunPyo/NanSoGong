package com.nansogong;

import com.nansogong.model.Integration;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.Member;
import com.nansogong.model.PosMenuMapping;
import com.nansogong.model.Store;
import com.nansogong.repository.IntegrationRepository;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.PosMenuMappingRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.UUID;

import static org.hamcrest.Matchers.contains;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 연동 목록 (#155 POS 메뉴 연결 화면용): 내 매장 연동만 · 종류로 거르기 · 인증 참조는 주지 않음.
 * POS 메뉴 연결 API 오류가 { code, message } 로 나가는지도 본다 (화면이 서버 문구를 그대로 보여 준다).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class IntegrationListFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired IntegrationRepository integrationRepository;
    @Autowired PosMenuMappingRepository mappingRepository;

    MockMvc mvc;
    Long memberId, storeId, posId, bankId;

    @BeforeEach
    void setUp() {
        mvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = storeRepository.save(Store.create(memberId, "%09d6".formatted(memberId), "연동카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        posId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.TOSS_PLACE, "TP-" + storeId, "secret/ref")).getId();
        bankId = integrationRepository.save(Integration.connect(storeId, IntegrationProvider.OPEN_BANKING, "OB-" + storeId, "secret/ref")).getId();
    }

    @Test
    void 내_매장_연동을_종류로_거르고_인증_참조는_주지_않는다() throws Exception {
        as(memberId, get("/api/stores/" + storeId + "/integrations"), null)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$", hasSize(2)))
                .andExpect(jsonPath("$[0].authRef").doesNotExist());
        as(memberId, get("/api/stores/" + storeId + "/integrations").param("provider", "TOSS_PLACE"), null)
                .andExpect(jsonPath("$[*].integrationId").value(contains(posId.intValue())))
                .andExpect(jsonPath("$[0].provider").value("TOSS_PLACE"))
                .andExpect(jsonPath("$[0].status").value("CONNECTED"));
        as(memberId, get("/api/stores/" + storeId + "/integrations").param("provider", "KAKAO"), null)
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"));
    }

    @Test
    void 남의_매장이면_403() throws Exception {
        as(newMember(), get("/api/stores/" + storeId + "/integrations"), null)
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("FORBIDDEN"));
    }

    @Test
    void POS_메뉴_연결_오류는_서버_문구를_message_로_준다() throws Exception {
        Long mappingId = mappingRepository.save(PosMenuMapping.unmapped(storeId, posId, "M001", "", "아메리카노")).getId();
        as(memberId, put("/api/stores/" + storeId + "/integrations/" + posId + "/pos-menu-mappings/" + mappingId), "{\"status\":\"MAPPED\"}")
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("INVALID_REQUEST"))
                .andExpect(jsonPath("$.message").value("연결할 메뉴(menuId)를 보내 주세요"));
    }

    private ResultActions as(Long member, MockHttpServletRequestBuilder request, String body) throws Exception {
        if (body != null) {
            request.contentType(MediaType.APPLICATION_JSON).content(body);
        }
        return mvc.perform(request.with(jwt().jwt(j -> j.subject(String.valueOf(member)))));
    }

    private Long newMember() {
        return memberRepository.save(Member.create("i" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }
}
