package com.nansogong.service;

import com.nansogong.dto.LockDeviceListResponse;
import com.nansogong.dto.LockDeviceResponse;
import com.nansogong.dto.LockPinRequest;
import com.nansogong.dto.LockSettingsRequest;
import com.nansogong.dto.LockSettingsResponse;
import com.nansogong.dto.PinLoginRequest;
import com.nansogong.model.LockScreen;
import com.nansogong.model.Member;
import com.nansogong.model.MemberLockDevice;
import com.nansogong.model.MemberStatus;
import com.nansogong.repository.MemberLockDeviceRepository;
import com.nansogong.repository.MemberRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 민감 정보 잠금 (#526): 잠금 설정 · 잠금 비밀번호 · 간편 로그인 기기.
 * 잠금 비밀번호를 5번 연속 틀리면 등록 기기를 모두 풀고, 계정 비밀번호로 다시 정할 때까지 쓸 수 없다.
 * 틀린 횟수는 오류 응답과 함께 저장해야 하므로 ResponseStatusException 으로는 되돌리지 않는다.
 * 잠금은 화면 차원의 보호다: 화면(LockGuard)만 잠금을 확인하고, 매출 API 는 잠금을 풀었는지 보지 않는다.
 */
@Service
@RequiredArgsConstructor
public class MemberLockService {

    static final int MAX_FAILURES = 5;
    /** 잠금 비밀번호를 바꿀 때 계정 비밀번호를 틀려도 되는 횟수. 넘으면 10분 동안 막는다 */
    static final int MAX_PASSWORD_FAILURES = 5;
    private static final Duration PASSWORD_FAILURE_WINDOW = Duration.ofMinutes(10);
    /** 이 기간 동안 간편 로그인에 쓰지 않은 기기는 등록을 푼다 */
    static final Duration DEVICE_IDLE_LIMIT = Duration.ofDays(90);
    private static final DefaultRedisScript<Long> COUNT_FAILURE = new DefaultRedisScript<>("""
            local count = redis.call('INCR', KEYS[1])
            if count == 1 then redis.call('PEXPIRE', KEYS[1], ARGV[1]) end
            return count
            """, Long.class);
    private static final List<LockScreen> DEFAULT_SCREENS = List.of(LockScreen.SALES, LockScreen.SALES_ANALYSIS);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MemberRepository members;
    private final MemberLockDeviceRepository devices;
    private final PasswordEncoder passwordEncoder;
    private final AuthCredentialService credentials;
    private final AuthSessionService sessions;
    private final JsonMapper jsonMapper;
    private final StringRedisTemplate redis;

    @Transactional(readOnly = true)
    public LockSettingsResponse get(Long memberId) {
        return response(members.findById(memberId).orElseThrow(this::loginAgain));
    }

    @Transactional
    public LockSettingsResponse saveSettings(Long memberId, String credentialVersion, LockSettingsRequest request) {
        Member member = lockedMember(memberId, credentialVersion);
        if (request.enabled() && member.getLockPinHash() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "잠금 비밀번호를 먼저 정해 주세요");
        }
        // 화면 순서를 고정해 같은 설정이 늘 같은 값으로 저장되게 한다
        List<LockScreen> screens = List.of(LockScreen.values()).stream().filter(request.screens()::contains).toList();
        member.changeLockSettings(jsonMapper.writeValueAsString(new Settings(request.enabled(), screens)));
        return response(member);
    }

    /**
     * 잠금 비밀번호를 바꾸면 예전 비밀번호로 등록한 기기도 모두 푼다. 지금 기기는 다시 등록한다.
     * 세션을 가진 사람이 계정 비밀번호를 계속 넣어 볼 수 없게, 틀린 횟수를 회원별로 세어 10분 동안 5번까지만 받는다.
     */
    @Transactional
    public LockSettingsResponse changePin(Long memberId, String credentialVersion, LockPinRequest request) {
        Member member = lockedMember(memberId, credentialVersion);
        String failureKey = "auth:lock-pin:password-failures:" + memberId;
        String failures = redis.opsForValue().get(failureKey);
        if (failures != null && Long.parseLong(failures) >= MAX_PASSWORD_FAILURES) throw tooManyPasswordFailures();
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72
                || !passwordEncoder.matches(request.password(), member.getPasswordHash())) {
            Long count = redis.execute(COUNT_FAILURE, List.of(failureKey), String.valueOf(PASSWORD_FAILURE_WINDOW.toMillis()));
            if (count == null || count >= MAX_PASSWORD_FAILURES) throw tooManyPasswordFailures();
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "계정 비밀번호가 올바르지 않아요");
        }
        redis.delete(failureKey);
        member.changeLockPin(passwordEncoder.encode(pinDigest(member, request.pin())));
        devices.deleteAllOfMember(memberId);
        return response(member);
    }

    @Transactional(noRollbackFor = ResponseStatusException.class)
    public void verify(Long memberId, String credentialVersion, String pin) {
        checkPin(lockedMember(memberId, credentialVersion), pin);
    }

    @Transactional
    public LockDeviceResponse registerDevice(Long memberId, String credentialVersion) {
        Member member = lockedMember(memberId, credentialVersion);
        if (member.getLockPinHash() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "잠금 비밀번호를 먼저 정해 주세요");
        }
        if (pinLocked(member)) throw lockedOut();
        UUID id = UUID.randomUUID();
        byte[] secret = new byte[32];
        RANDOM.nextBytes(secret);
        String key = id + "." + Base64.getUrlEncoder().withoutPadding().encodeToString(secret);
        devices.save(MemberLockDevice.create(id, memberId, digest(key), credentials.version(member)));
        return new LockDeviceResponse(key);
    }

    /** 등록한 기기 목록. 오래 쓰지 않았거나 계정 비밀번호가 바뀌어 더 쓸 수 없는 기기는 이때 지운다 */
    @Transactional
    public List<LockDeviceListResponse> listDevices(Long memberId, String credentialVersion) {
        Member member = lockedMember(memberId, credentialVersion);
        String version = credentials.version(member);
        List<LockDeviceListResponse> usable = new ArrayList<>();
        for (MemberLockDevice device : devices.findAllByMemberIdOrderByCreatedAtDesc(memberId)) {
            if (expired(device) || !credentials.matches(version, device.getCredentialVersion())) devices.delete(device);
            else usable.add(LockDeviceListResponse.from(device));
        }
        return usable;
    }

    @Transactional
    public void removeDevice(Long memberId, UUID deviceId) {
        devices.deleteOfMember(deviceId, memberId);
    }

    /** 간편 로그인: 기기 키로 회원을 찾고 잠금 비밀번호를 확인한 뒤 일반 로그인과 같은 세션을 만든다 */
    @Transactional(noRollbackFor = ResponseStatusException.class)
    public AuthSessionService.IssuedSession pinLogin(PinLoginRequest request) {
        MemberLockDevice device = deviceId(request.deviceKey()).flatMap(devices::findById)
                .filter(found -> credentials.matches(found.getKeyHash(), digest(request.deviceKey())))
                .orElseThrow(this::unknownDevice);
        Member member = members.findForPasswordReset(device.getMemberId()).orElseThrow(this::unknownDevice);
        // 계정 비밀번호가 바뀌었거나 이용할 수 없는 계정이거나 오래 쓰지 않았으면 이 기기 등록은 더 쓰지 않는다
        if (member.getStatus() != MemberStatus.ACTIVE || expired(device)
                || !credentials.matches(credentials.version(member), device.getCredentialVersion())) {
            devices.delete(device);
            throw unknownDevice();
        }
        checkPin(member, request.pin());
        device.used();
        return sessions.create(member, request.rememberMe());
    }

    private void checkPin(Member member, String pin) {
        if (member.getLockPinHash() == null) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "잠금 비밀번호를 먼저 정해 주세요");
        }
        if (pinLocked(member)) throw lockedOut();
        if (passwordEncoder.matches(pinDigest(member, pin), member.getLockPinHash())) {
            member.lockPinPassed();
            return;
        }
        member.lockPinFailed();
        if (pinLocked(member)) {
            devices.deleteAllOfMember(member.getId());
            throw lockedOut();
        }
        throw new ResponseStatusException(HttpStatus.BAD_REQUEST,
                "잠금 비밀번호가 맞지 않아요. " + (MAX_FAILURES - member.getLockPinFailures()) + "번 더 틀리면 다시 정해야 해요");
    }

    /** 틀린 횟수를 셀 때 동시에 들어온 요청이 서로 덮어쓰지 않게 회원 행을 잠근다. 잠금을 기다리는 사이 바뀐 자격도 거절한다 */
    private Member lockedMember(Long memberId, String credentialVersion) {
        Member member = members.findForPasswordReset(memberId).orElseThrow(this::loginAgain);
        if (member.getStatus() != MemberStatus.ACTIVE
                || !credentials.matches(credentials.version(member), credentialVersion)) throw loginAgain();
        return member;
    }

    private LockSettingsResponse response(Member member) {
        Settings settings = member.getLockSettings() == null ? new Settings(false, DEFAULT_SCREENS)
                : jsonMapper.readValue(member.getLockSettings(), Settings.class);
        return new LockSettingsResponse(settings.enabled() && member.getLockPinHash() != null, settings.screens(),
                member.getLockPinHash() != null, pinLocked(member));
    }

    private static boolean pinLocked(Member member) { return member.getLockPinFailures() >= MAX_FAILURES; }

    /**
     * 6자리는 경우의 수가 100만 개뿐이라 BCrypt 만으로는 DB 가 유출되면 금방 풀린다.
     * 서버 비밀값(JWT 서명 키)으로 HMAC 한 뒤 BCrypt 에 넣어, DB 만 유출된 경우에는 맞춰 볼 수 없게 한다.
     */
    private String pinDigest(Member member, String pin) { return credentials.fingerprint("lock-pin", member.getId() + "\n" + pin); }

    private static boolean expired(MemberLockDevice device) {
        Instant lastActive = device.getLastUsedAt() != null ? device.getLastUsedAt() : device.getCreatedAt();
        return lastActive != null && lastActive.isBefore(Instant.now().minus(DEVICE_IDLE_LIMIT));
    }

    private static Optional<UUID> deviceId(String key) {
        if (key.length() != 80 || key.charAt(36) != '.' || !key.substring(37).matches("[A-Za-z0-9_-]{43}")) {
            return Optional.empty();
        }
        try { return Optional.of(UUID.fromString(key.substring(0, 36))); }
        catch (IllegalArgumentException malformed) { return Optional.empty(); }
    }

    private String digest(String key) { return credentials.fingerprint("lock-device", key); }

    private ResponseStatusException lockedOut() {
        return new ResponseStatusException(HttpStatus.FORBIDDEN, "잠금 비밀번호를 5번 틀렸어요. 아이디로 로그인한 뒤 잠금 비밀번호를 다시 정해 주세요");
    }

    private ResponseStatusException tooManyPasswordFailures() {
        return new ResponseStatusException(HttpStatus.TOO_MANY_REQUESTS, "계정 비밀번호를 여러 번 틀렸어요. 10분 뒤에 다시 시도해 주세요");
    }

    private ResponseStatusException unknownDevice() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "이 기기는 간편 로그인이 등록되어 있지 않아요. 아이디로 로그인해 주세요");
    }

    private ResponseStatusException loginAgain() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요");
    }

    private record Settings(boolean enabled, List<LockScreen> screens) {}
}
