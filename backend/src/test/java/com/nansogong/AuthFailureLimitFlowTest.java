package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.repository.MemberRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.util.ArrayList;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 로그인 · 비밀번호 변경에서 비밀번호를 10분 안에 5번 틀리면 막는다 (#533) */
@SpringBootTest(properties = {"app.verification.mode=mock", "app.jwt.secret=TEST-ONLY-limit-signing-0123456789-0123456789"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class AuthFailureLimitFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "LimitTest123!";
    private static final String WRONG = "WrongTest123!";
    @Autowired MockMvc mvc;
    @Autowired MemberRepository members;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;

    @BeforeEach
    void seed() {
        // Testcontainers 전용 DB다. 개발용 DB나 사용자 계정은 사용하지 않는다.
        jdbc.execute("TRUNCATE TABLE member CASCADE");
        try (var connection = redis.getConnectionFactory().getConnection()) { connection.serverCommands().flushDb(); }
        members.saveAndFlush(Member.create("limitowner", passwords.encode(PASSWORD), "제한테스트", "01000003001"));
        members.saveAndFlush(Member.create("limitother", passwords.encode(PASSWORD), "다른테스트", "01000003002"));
    }

    @Test
    void fiveWrongPasswordsBlockThatLoginIdEvenWithTheRightPassword() throws Exception {
        for (int i = 0; i < 4; i++) login("limitowner", WRONG).andExpect(status().isUnauthorized());
        login("limitowner", WRONG).andExpect(status().isTooManyRequests())
                .andExpect(jsonPath("$.code").value("RATE_LIMITED"))
                .andExpect(jsonPath("$.message").value("비밀번호를 여러 번 틀렸어요. 10분 뒤에 다시 시도해 주세요"))
                .andExpect(result -> assertThat(Long.parseLong(result.getResponse().getHeader("Retry-After"))).isBetween(590L, 600L));
        login("limitowner", PASSWORD).andExpect(status().isTooManyRequests());
        // 다른 아이디는 막히지 않는다
        login("limitother", PASSWORD).andExpect(status().isOk());
        // 키에 아이디 원문을 남기지 않는다
        assertThat(redis.keys("auth:failures:*")).hasSize(1).allSatisfy(key -> assertThat(key).doesNotContain("limitowner"));
    }

    @Test
    void concurrentWrongPasswordsCannotGetPastTheLimit() throws Exception {
        // 동시에 보내도 비교 전에 횟수를 먼저 올리므로, 401(비교 후 틀림)은 4번뿐이고 나머지는 모두 429
        int requests = 20;
        var start = new CountDownLatch(1);
        var pool = Executors.newFixedThreadPool(requests);
        try {
            var tasks = new ArrayList<Callable<Integer>>();
            for (int i = 0; i < requests; i++) tasks.add(() -> {
                start.await();
                return login("limitowner", WRONG).andReturn().getResponse().getStatus();
            });
            var futures = tasks.stream().map(pool::submit).toList();
            start.countDown();
            var statuses = new ArrayList<Integer>();
            for (var future : futures) statuses.add(future.get());
            assertThat(statuses).filteredOn(code -> code == 401).hasSize(4);
            assertThat(statuses).filteredOn(code -> code == 429).hasSize(requests - 4);
        } finally {
            pool.shutdownNow();
        }
        login("limitowner", PASSWORD).andExpect(status().isTooManyRequests());
    }

    @Test
    void unknownLoginIdsAreCountedTheSameWay() throws Exception {
        for (int i = 0; i < 4; i++) login("nobody", WRONG).andExpect(status().isUnauthorized());
        login("nobody", WRONG).andExpect(status().isTooManyRequests());
    }

    @Test
    void aSuccessfulLoginClearsTheCount() throws Exception {
        for (int i = 0; i < 4; i++) login("limitowner", WRONG).andExpect(status().isUnauthorized());
        login("limitowner", PASSWORD).andExpect(status().isOk());
        for (int i = 0; i < 4; i++) login("limitowner", WRONG).andExpect(status().isUnauthorized());
        login("limitowner", PASSWORD).andExpect(status().isOk());
    }

    @Test
    void wrongCurrentPasswordsAreLimitedWhenChangingThePassword() throws Exception {
        String token = accessToken("limitowner");
        for (int i = 0; i < 4; i++) changePassword(token, WRONG).andExpect(status().isBadRequest());
        changePassword(token, WRONG).andExpect(status().isTooManyRequests());
        changePassword(token, PASSWORD).andExpect(status().isTooManyRequests());
        assertThat(passwords.matches(PASSWORD, members.findByLoginId("limitowner").orElseThrow().getPasswordHash())).isTrue();

        // 다른 회원은 영향이 없고, 맞히면 센 횟수를 지운다
        String other = accessToken("limitother");
        changePassword(other, WRONG).andExpect(status().isBadRequest());
        changePassword(other, PASSWORD).andExpect(status().isOk());
    }

    private ResultActions login(String loginId, String password) throws Exception {
        return mvc.perform(post("/api/auth/login").header("X-Nansogong-Auth", "1").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("loginId", loginId, "password", password))));
    }
    private String accessToken(String loginId) throws Exception {
        var result = login(loginId, PASSWORD).andExpect(status().isOk()).andReturn();
        return JSON.readTree(result.getResponse().getContentAsByteArray()).get("accessToken").asString();
    }
    private ResultActions changePassword(String token, String currentPassword) throws Exception {
        return mvc.perform(patch("/api/me").header("Authorization", "Bearer " + token).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("name", "제한테스트", "currentPassword", currentPassword,
                        "password", "NewLimit456!", "passwordConfirm", "NewLimit456!"))));
    }
}
