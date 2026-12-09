package com.nansogong;

import com.nansogong.model.Member;
import com.nansogong.repository.MemberRepository;
import com.nansogong.service.AuthCookieService;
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
import org.springframework.test.web.servlet.MvcResult;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;

import java.util.List;
import java.util.Map;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.cookie;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/** 잠금 설정 → 잠금 비밀번호 → 잠금 해제 → 기기 등록 → 간편 로그인 → 5번 틀리면 해제 (#526) */
@SpringBootTest(properties = {"app.verification.mode=mock", "app.jwt.secret=TEST-ONLY-lock-signing-0123456789-0123456789"})
@AutoConfigureMockMvc
@Import(TestcontainersConfig.class)
class MemberLockFlowTest {
    private static final JsonMapper JSON = JsonMapper.builder().build();
    private static final String PASSWORD = "LockTest123!";
    private static final String PIN = "482915";
    @Autowired MockMvc mvc;
    @Autowired MemberRepository members;
    @Autowired PasswordEncoder passwords;
    @Autowired JdbcTemplate jdbc;
    @Autowired StringRedisTemplate redis;
    private String access;

    @BeforeEach
    void seed() throws Exception {
        // Testcontainers 전용 DB다. 개발용 DB나 사용자 계정은 사용하지 않는다.
        jdbc.execute("TRUNCATE TABLE member CASCADE");
        try (var connection = redis.getConnectionFactory().getConnection()) { connection.serverCommands().flushDb(); }
        members.saveAndFlush(Member.create("lockowner", passwords.encode(PASSWORD), "잠금테스트", "01000002001"));
        members.saveAndFlush(Member.create("lockother", passwords.encode(PASSWORD), "다른테스트", "01000002002"));
        access = login("lockowner");
    }

    @Test
    void startsOffWithDefaultScreensAndCannotBeTurnedOnBeforeAPinIsSet() throws Exception {
        mvc.perform(get("/api/me/lock").header("Authorization", "Bearer " + access)).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.pinSet").value(false))
                .andExpect(jsonPath("$.pinLocked").value(false))
                .andExpect(jsonPath("$.screens.length()").value(1)).andExpect(jsonPath("$.screens[0]").value("FINANCE"));
        settings(true, List.of("FINANCE")).andExpect(status().isConflict());
        verify("000000").andExpect(status().isConflict());
        mvc.perform(post("/api/me/lock/devices").header("Authorization", "Bearer " + access)).andExpect(status().isConflict());
    }

    @Test
    void savesSettingsPerMemberAfterSettingAPin() throws Exception {
        setPin(PASSWORD, PIN).andExpect(status().isOk()).andExpect(jsonPath("$.pinSet").value(true));
        settings(true, List.of("COUPON", "INVENTORY")).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true))
                .andExpect(jsonPath("$.screens.length()").value(2))
                .andExpect(jsonPath("$.screens[0]").value("INVENTORY")).andExpect(jsonPath("$.screens[1]").value("COUPON"));
        settings(true, List.of("UNKNOWN")).andExpect(status().isBadRequest());
        mvc.perform(get("/api/me/lock").header("Authorization", "Bearer " + login("lockother")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.pinSet").value(false));
        String hash = jdbc.queryForObject("SELECT lock_pin_hash FROM member WHERE login_id = 'lockowner'", String.class);
        assertThat(hash).isNotNull().doesNotContain(PIN);
        // 서버 비밀값으로 HMAC 한 뒤 해시한다: DB 의 해시만으로는 6자리를 맞춰 볼 수 없다
        assertThat(passwords.matches(PIN, hash)).isFalse();
    }

    @Test
    void pinNeedsTheAccountPasswordAndSixDigits() throws Exception {
        setPin("WrongPass1!", PIN).andExpect(status().isBadRequest());
        setPin(PASSWORD, "12345").andExpect(status().isBadRequest());
        setPin(PASSWORD, "12a456").andExpect(status().isBadRequest());
        mvc.perform(get("/api/me/lock").header("Authorization", "Bearer " + access)).andExpect(jsonPath("$.pinSet").value(false));
    }

    @Test
    void wrongAccountPasswordsAreLimitedWhenSettingThePin() throws Exception {
        for (int i = 0; i < 4; i++) setPin("WrongPass1!", PIN).andExpect(status().isBadRequest());
        setPin("WrongPass1!", PIN).andExpect(status().isTooManyRequests());
        setPin(PASSWORD, PIN).andExpect(status().isTooManyRequests());
        mvc.perform(get("/api/me/lock").header("Authorization", "Bearer " + access)).andExpect(jsonPath("$.pinSet").value(false));

        // 다른 회원은 막히지 않고, 맞히면 센 횟수를 지운다
        access = login("lockother");
        setPin("WrongPass1!", PIN).andExpect(status().isBadRequest());
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        for (int i = 0; i < 4; i++) setPin("WrongPass1!", PIN).andExpect(status().isBadRequest());
    }

    @Test
    void listsRegisteredDevicesAndReleasesOnesUnusedForNinetyDays() throws Exception {
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        String oldKey = registerDevice(), key = registerDevice();
        pinLogin(key, PIN).andExpect(status().isOk());
        devices(access).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.deviceId == '" + key.substring(0, 36) + "')].lastUsedAt").isNotEmpty())
                .andExpect(jsonPath("$[0].deviceKey").doesNotExist());
        devices(login("lockother")).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(0));

        jdbc.update("UPDATE member_lock_device SET created_at = now() - interval '91 days' WHERE device_id = ?::uuid", oldKey.substring(0, 36));
        pinLogin(oldKey, PIN).andExpect(status().isUnauthorized());
        devices(access).andExpect(jsonPath("$.length()").value(1)).andExpect(jsonPath("$[0].deviceId").value(key.substring(0, 36)));

        jdbc.update("UPDATE member_lock_device SET last_used_at = now() - interval '91 days'");
        devices(access).andExpect(jsonPath("$.length()").value(0));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM member_lock_device", Integer.class)).isZero();
    }

    @Test
    void verifyCountsFailuresAndAPassResetsTheCount() throws Exception {
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        verify("111111").andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.message").value("잠금 비밀번호가 맞지 않아요. 4번 더 틀리면 다시 정해야 해요"));
        verify(PIN).andExpect(status().isNoContent());
        for (int i = 0; i < 4; i++) verify("111111").andExpect(status().isBadRequest());
        verify(PIN).andExpect(status().isNoContent());
    }

    @Test
    void pinLoginWorksOnlyOnARegisteredDeviceAndIssuesANormalSession() throws Exception {
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        String key = registerDevice();
        assertThat(jdbc.queryForObject("SELECT key_hash FROM member_lock_device", String.class)).doesNotContain(key);

        var result = pinLogin(key, PIN).andExpect(status().isOk())
                .andExpect(cookie().exists(AuthCookieService.NAME)).andReturn();
        mvc.perform(get("/api/me").header("Authorization", "Bearer " + body(result, "accessToken")))
                .andExpect(status().isOk()).andExpect(jsonPath("$.loginId").value("lockowner"));

        pinLogin(key, "111111").andExpect(status().isBadRequest());
        pinLogin(key.substring(0, 37) + "A".repeat(43), PIN).andExpect(status().isUnauthorized());
        pinLogin("not-a-device-key", PIN).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/auth/pin-login").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("deviceKey", key, "pin", PIN)))).andExpect(status().isForbidden());

        String deviceId = key.substring(0, 36);
        mvc.perform(delete("/api/me/lock/devices/" + deviceId).header("Authorization", "Bearer " + access)).andExpect(status().isNoContent());
        pinLogin(key, PIN).andExpect(status().isUnauthorized());
    }

    @Test
    void fiveWrongPinsReleaseAllDevicesUntilThePinIsSetAgain() throws Exception {
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        String key = registerDevice(), otherKey = registerDevice();
        for (int i = 0; i < 4; i++) pinLogin(key, "111111").andExpect(status().isBadRequest());
        pinLogin(key, "111111").andExpect(status().isForbidden());

        pinLogin(otherKey, PIN).andExpect(status().isUnauthorized());
        verify(PIN).andExpect(status().isForbidden());
        mvc.perform(get("/api/me/lock").header("Authorization", "Bearer " + access)).andExpect(jsonPath("$.pinLocked").value(true));
        mvc.perform(post("/api/me/lock/devices").header("Authorization", "Bearer " + access)).andExpect(status().isForbidden());

        setPin(PASSWORD, "735102").andExpect(status().isOk()).andExpect(jsonPath("$.pinLocked").value(false));
        verify("735102").andExpect(status().isNoContent());
        pinLogin(registerDevice(), "735102").andExpect(status().isOk());
    }

    @Test
    void changingThePinOrTheAccountPasswordReleasesRegisteredDevices() throws Exception {
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        String key = registerDevice();
        setPin(PASSWORD, "735102").andExpect(status().isOk());
        pinLogin(key, "735102").andExpect(status().isUnauthorized());

        key = registerDevice();
        mvc.perform(patch("/api/me").header("Authorization", "Bearer " + access).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("name", "잠금테스트", "currentPassword", PASSWORD,
                        "password", "NewLock456!", "passwordConfirm", "NewLock456!")))).andExpect(status().isOk());
        pinLogin(key, "735102").andExpect(status().isUnauthorized());
        assertThat(jdbc.queryForObject("SELECT count(*) FROM member_lock_device", Integer.class)).isZero();
    }

    @Test
    void lockApisNeedLoginAndDevicesOfOtherMembersCannotBeRemoved() throws Exception {
        mvc.perform(get("/api/me/lock")).andExpect(status().isUnauthorized());
        mvc.perform(post("/api/me/lock/verifications").contentType(MediaType.APPLICATION_JSON).content("{\"pin\":\"482915\"}"))
                .andExpect(status().isUnauthorized());
        setPin(PASSWORD, PIN).andExpect(status().isOk());
        String key = registerDevice();
        mvc.perform(delete("/api/me/lock/devices/" + key.substring(0, 36)).header("Authorization", "Bearer " + login("lockother")))
                .andExpect(status().isNoContent());
        pinLogin(key, PIN).andExpect(status().isOk());
    }

    private String login(String loginId) throws Exception {
        var result = mvc.perform(post("/api/auth/login").header("X-Nansogong-Auth", "1").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("loginId", loginId, "password", PASSWORD)))).andExpect(status().isOk()).andReturn();
        return body(result, "accessToken");
    }
    private ResultActions settings(boolean enabled, List<String> screens) throws Exception {
        return mvc.perform(put("/api/me/lock/settings").header("Authorization", "Bearer " + access).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("enabled", enabled, "screens", screens))));
    }
    private ResultActions setPin(String password, String pin) throws Exception {
        return mvc.perform(put("/api/me/lock/pin").header("Authorization", "Bearer " + access).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("password", password, "pin", pin))));
    }
    private ResultActions devices(String token) throws Exception {
        return mvc.perform(get("/api/me/lock/devices").header("Authorization", "Bearer " + token));
    }
    private ResultActions verify(String pin) throws Exception {
        return mvc.perform(post("/api/me/lock/verifications").header("Authorization", "Bearer " + access).contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("pin", pin))));
    }
    private String registerDevice() throws Exception {
        var result = mvc.perform(post("/api/me/lock/devices").header("Authorization", "Bearer " + access))
                .andExpect(status().isCreated()).andReturn();
        return body(result, "deviceKey");
    }
    private ResultActions pinLogin(String key, String pin) throws Exception {
        return mvc.perform(post("/api/auth/pin-login").header("X-Nansogong-Auth", "1").contentType(MediaType.APPLICATION_JSON)
                .content(JSON.writeValueAsBytes(Map.of("deviceKey", key, "pin", pin))));
    }
    private String body(MvcResult result, String key) throws Exception {
        return JSON.readTree(result.getResponse().getContentAsByteArray()).get(key).asString();
    }
}
