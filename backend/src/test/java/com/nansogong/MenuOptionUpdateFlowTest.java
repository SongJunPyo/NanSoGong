package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.model.Menu;
import com.nansogong.model.MenuSource;
import com.nansogong.model.Store;
import com.nansogong.repository.MemberRepository;
import com.nansogong.repository.MenuRepository;
import com.nansogong.repository.StoreRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * 옵션 수정 흐름 (#70): HTTP 요청 → 요청 검증(@Valid) → 저장 → 응답까지 실제 DB(Testcontainers)로 따라간다.
 * 서비스 단위 테스트(MenuOptionUpdateTest)가 보지 않는 요청 검증을 여기서 확인한다 (PR #81 리뷰).
 */
@SpringBootTest
@Import(TestcontainersConfig.class)
@Transactional
class MenuOptionUpdateFlowTest {

    @Autowired WebApplicationContext context;
    @Autowired MemberRepository memberRepository;
    @Autowired StoreRepository storeRepository;
    @Autowired MenuRepository menuRepository;

    MockMvc mockMvc;
    Long memberId, storeId, americanoId, shotId;
    String optionUrl;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();
        memberId = newMember();
        storeId = storeRepository.save(Store.create(memberId, "%09d1".formatted(memberId), "옵션카페", "사장", LocalDate.of(2026, 1, 1))).getId();
        americanoId = menuRepository.save(Menu.create(storeId, "아메리카노", "커피", new BigDecimal("4000"), MenuSource.MANUAL)).getId();
        shotId = menuRepository.save(Menu.createOption(storeId, americanoId, "샷 추가", new BigDecimal("500"), MenuSource.MANUAL)).getId();
        optionUrl = "/api/stores/" + storeId + "/menus/" + americanoId + "/options/" + shotId;
    }

    @Test
    void 옵션을_0원으로_고치면_200_저장된다() throws Exception {
        putJson(optionUrl, memberId, "{\"name\":\"얼음 적게\",\"price\":0}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.id").value(shotId))
                .andExpect(jsonPath("$.price").value(0));

        Menu saved = menuRepository.findById(shotId).orElseThrow();
        assertThat(saved.getName()).isEqualTo("얼음 적게");
        assertThat(saved.getPrice()).isEqualByComparingTo("0");
    }

    @Test
    void 요청_검증에_걸리면_400_그대로() throws Exception {
        putJson(optionUrl, memberId, "{\"name\":\"샷 추가\",\"price\":-1}").andExpect(status().isBadRequest());       // 음수 (@PositiveOrZero)
        putJson(optionUrl, memberId, "{\"name\":\"샷 추가\",\"price\":0.001}").andExpect(status().isBadRequest());    // 소수 셋째 자리 (@Digits)
        putJson(optionUrl, memberId, "{\"name\":\"샷 추가\"}").andExpect(status().isBadRequest());                    // 가격 없음 (@NotNull)
        putJson(optionUrl, memberId, "{\"name\":\"  \",\"price\":500}").andExpect(status().isBadRequest());           // 공백 이름 (@NotBlank)
        putJson(optionUrl, memberId, "{\"name\":\"" + "가".repeat(101) + "\",\"price\":500}").andExpect(status().isBadRequest());   // 101자 (@Size)

        Menu option = menuRepository.findById(shotId).orElseThrow();
        assertThat(option.getName()).isEqualTo("샷 추가");
        assertThat(option.getPrice()).isEqualByComparingTo("500");
    }

    @Test
    void 메뉴_수정_주소로_옵션을_고치면_400() throws Exception {
        putJson("/api/stores/" + storeId + "/menus/" + shotId, memberId,
                "{\"name\":\"샷 두 번\",\"category\":\"커피\",\"price\":1000,\"spec\":null}")
                .andExpect(status().isBadRequest());
        assertThat(menuRepository.findById(shotId).orElseThrow().getName()).isEqualTo("샷 추가");
    }

    @Test
    void 남의_매장이면_403_그대로() throws Exception {
        Long intruderId = newMember();
        putJson(optionUrl, intruderId, "{\"name\":\"몰래옵션\",\"price\":0}").andExpect(status().isForbidden());
        assertThat(menuRepository.findById(shotId).orElseThrow().getPrice()).isEqualByComparingTo("500");
    }

    private ResultActions putJson(String url, Long asMemberId, String body) throws Exception {
        return mockMvc.perform(put(url).contentType(MediaType.APPLICATION_JSON).content(body)
                .with(jwt().jwt(j -> j.subject(String.valueOf(asMemberId)))));
    }

    private Long newMember() {
        return memberRepository.save(
                Member.create("t" + UUID.randomUUID().toString().substring(0, 20), "hash", "테스트", "010-0000-0000")).getId();
    }
}
