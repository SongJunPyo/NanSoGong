package com.nansogong;

import com.nansogong.controller.HomeReadController;
import com.nansogong.common.GlobalExceptionHandler;
import com.nansogong.service.HomeReadService;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.security.oauth2.server.resource.authentication.JwtAuthenticationToken;
import org.springframework.security.web.method.annotation.AuthenticationPrincipalArgumentResolver;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.CannotCreateTransactionException;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.Mockito.mock;
import static org.mockito.Mockito.when;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 실제 HTTP 예외 선택·변환을 확인한다. DB와 외부 서버는 사용하지 않는다. */
class HomeReadErrorResponseTest {
    private final HomeReadService homes = mock(HomeReadService.class);
    private MockMvc mvc;

    @BeforeEach void setup() {
        SecurityContextHolder.getContext().setAuthentication(new JwtAuthenticationToken(
                Jwt.withTokenValue("test-only").header("alg", "none").subject("1").build()));
        mvc = MockMvcBuilders.standaloneSetup(new HomeReadController(homes))
                .setCustomArgumentResolvers(new AuthenticationPrincipalArgumentResolver())
                .setControllerAdvice(new GlobalExceptionHandler(), new GlobalExceptionHandler.Legacy()).build();
    }

    @AfterEach void clearSecurity() { SecurityContextHolder.clearContext(); }

    @Test void cannotOpenADatabaseTransactionReturns503AndDoesNotExposeTheConnection() throws Exception {
        when(homes.overview(1L, 2L)).thenThrow(new CannotCreateTransactionException("jdbc:postgresql://private-db/test-secret"));
        String body = mvc.perform(get("/api/stores/2/home")).andExpect(status().isServiceUnavailable())
                .andExpect(jsonPath("$.code").value("HOME_UNAVAILABLE"))
                .andExpect(jsonPath("$.message").isNotEmpty()).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("jdbc", "private-db", "test-secret");
    }

    @Test void unexpectedProgrammingErrorsRemain500AndNeverExposeTheirMessage() throws Exception {
        when(homes.overview(1L, 2L)).thenThrow(new IllegalStateException("private-details"));
        String body = mvc.perform(get("/api/stores/2/home")).andExpect(status().isInternalServerError())
                .andExpect(jsonPath("$.code").value("HOME_INTERNAL_ERROR")).andReturn().getResponse().getContentAsString();
        assertThat(body).doesNotContain("private-details");
    }
}
