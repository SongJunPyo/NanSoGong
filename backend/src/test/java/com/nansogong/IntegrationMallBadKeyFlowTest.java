package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;

import java.time.LocalDate;
import java.util.UUID;

import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 암호화 키(CREDENTIAL_ENCRYPTION_KEY)가 Base64 32바이트가 아니어도 서버는 뜬다 (#465 리뷰).
 * 그 키를 처음 쓰는 기능이라 dev 비밀값이 검증된 적이 없다: 잘못돼 있으면 쇼핑몰 연결만 503 이고 나머지는 그대로다.
 */
@SpringBootTest(properties = "app.crypto.credential-key=not-a-32-byte-key")
@Import(TestcontainersConfig.class)
class IntegrationMallBadKeyFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;

    @Test
    void serverStartsAndConnectIsUnavailable() throws Exception {
        MockMvc mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        Long member = memberRepository.save(Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "사장", "010-0000-0000")).getId();
        Long store = storeRepository.save(Store.create(member, "%09d1".formatted(member), "키카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        String base = "/api/stores/" + store + "/integrations/malls";

        mockMvc.perform(post(base + "/saebyeok/connect-requests").with(jwt().jwt(j -> j.subject(String.valueOf(member)))))
                .andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("INTEGRATION_MALL_NOT_CONFIGURED"));
        mockMvc.perform(get(base).with(jwt().jwt(j -> j.subject(String.valueOf(member)))))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[0].status").value("NOT_CONNECTED"));
    }
}
