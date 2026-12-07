package com.nansogong.service;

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
import org.springframework.http.HttpStatus;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.SecureRandom;
import java.util.Base64;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

/**
 * 민감 정보 잠금 (#526): 잠금 설정 · 잠금 비밀번호 · 간편 로그인 기기.
 * 잠금 비밀번호를 5번 연속 틀리면 등록 기기를 모두 풀고, 계정 비밀번호로 다시 정할 때까지 쓸 수 없다.
 * 틀린 횟수는 오류 응답과 함께 저장해야 하므로 ResponseStatusException 으로는 되돌리지 않는다.
 */
@Service
@RequiredArgsConstructor
public class MemberLockService {

    static final int MAX_FAILURES = 5;
    private static final List<LockScreen> DEFAULT_SCREENS = List.of(LockScreen.SALES, LockScreen.SALES_ANALYSIS);
    private static final SecureRandom RANDOM = new SecureRandom();

    private final MemberRepository members;
    private final MemberLockDeviceRepository devices;
    private final PasswordEncoder passwordEncoder;
    private final AuthCredentialService credentials;
    private final AuthSessionService sessions;
    private final JsonMapper jsonMapper;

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

    /** 잠금 비밀번호를 바꾸면 예전 비밀번호로 등록한 기기도 모두 푼다. 지금 기기는 다시 등록한다 */
    @Transactional
    public LockSettingsResponse changePin(Long memberId, String credentialVersion, LockPinRequest request) {
        Member member = lockedMember(memberId, credentialVersion);
        if (request.password().getBytes(StandardCharsets.UTF_8).length > 72
                || !passwordEncoder.matches(request.password(), member.getPasswordHash())) {
            throw new ResponseStatusException(HttpStatus.BAD_REQUEST, "계정 비밀번호가 올바르지 않아요");
        }
        member.changeLockPin(passwordEncoder.encode(request.pin()));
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
        // 계정 비밀번호가 바뀌었거나 이용할 수 없는 계정이면 이 기기 등록은 더 쓰지 않는다
        if (member.getStatus() != MemberStatus.ACTIVE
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
        if (passwordEncoder.matches(pin, member.getLockPinHash())) {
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

    private ResponseStatusException unknownDevice() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "이 기기는 간편 로그인이 등록되어 있지 않아요. 아이디로 로그인해 주세요");
    }

    private ResponseStatusException loginAgain() {
        return new ResponseStatusException(HttpStatus.UNAUTHORIZED, "다시 로그인해 주세요");
    }

    private record Settings(boolean enabled, List<LockScreen> screens) {}
}
