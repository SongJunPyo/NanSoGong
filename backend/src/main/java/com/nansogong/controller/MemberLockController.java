package com.nansogong.controller;

import com.nansogong.dto.LockDeviceListResponse;
import com.nansogong.dto.LockDeviceResponse;
import com.nansogong.dto.LockPinRequest;
import com.nansogong.dto.LockPinVerifyRequest;
import com.nansogong.dto.LockSettingsRequest;
import com.nansogong.dto.LockSettingsResponse;
import com.nansogong.dto.PinLoginRequest;
import com.nansogong.dto.TokenResponse;
import com.nansogong.service.AuthCookieService;
import com.nansogong.service.MemberLockService;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.security.SecurityRequirements;
import jakarta.servlet.http.HttpServletResponse;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.PutMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;

import java.util.List;
import java.util.UUID;

/** 민감 정보 잠금 (#526). /api/me/lock/** 는 토큰이 필요하고, 간편 로그인(/api/auth/pin-login)은 토큰 없이 들어온다 */
@RestController
@RequestMapping("/api")
@RequiredArgsConstructor
public class MemberLockController {

    private final MemberLockService lock;
    private final AuthCookieService cookies;

    @GetMapping("/me/lock")
    public LockSettingsResponse get(@AuthenticationPrincipal Jwt jwt) {
        return lock.get(Long.valueOf(jwt.getSubject()));
    }

    @PutMapping("/me/lock/settings")
    public LockSettingsResponse saveSettings(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody LockSettingsRequest request) {
        return lock.saveSettings(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("credentialVersion"), request);
    }

    /** 계정 비밀번호를 틀리면 400, 10분 안에 5번 틀리면 429 */
    @PutMapping("/me/lock/pin")
    public LockSettingsResponse changePin(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody LockPinRequest request) {
        return lock.changePin(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("credentialVersion"), request);
    }

    /** 잠근 화면에 들어갈 때 확인. 맞으면 204, 틀리면 400(남은 횟수), 5번 틀리면 403 */
    @PostMapping("/me/lock/verifications")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void verify(@AuthenticationPrincipal Jwt jwt, @Valid @RequestBody LockPinVerifyRequest request) {
        lock.verify(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("credentialVersion"), request.pin());
    }

    /** 지금 기기를 간편 로그인 기기로 등록. 받은 deviceKey 는 기기에 보관한다 */
    @PostMapping("/me/lock/devices")
    @ResponseStatus(HttpStatus.CREATED)
    public LockDeviceResponse registerDevice(@AuthenticationPrincipal Jwt jwt) {
        return lock.registerDevice(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("credentialVersion"));
    }

    /** 등록한 간편 로그인 기기 목록. 90일 동안 쓰지 않은 기기는 빠진다 */
    @GetMapping("/me/lock/devices")
    public List<LockDeviceListResponse> listDevices(@AuthenticationPrincipal Jwt jwt) {
        return lock.listDevices(Long.valueOf(jwt.getSubject()), jwt.getClaimAsString("credentialVersion"));
    }

    @DeleteMapping("/me/lock/devices/{deviceId}")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    public void removeDevice(@AuthenticationPrincipal Jwt jwt, @PathVariable UUID deviceId) {
        lock.removeDevice(Long.valueOf(jwt.getSubject()), deviceId);
    }

    /** 간편 로그인. 틀리면 400(남은 횟수), 등록이 없거나 풀렸으면 401, 5번 틀리면 403 → 아이디로 로그인 */
    @PostMapping("/auth/pin-login")
    @SecurityRequirements
    @Parameter(name = "X-Nansogong-Auth", in = ParameterIn.HEADER, required = true,
            description = "로그인 CSRF 방어용 필수 헤더",
            schema = @Schema(type = "string", allowableValues = {"1"}, defaultValue = "1"))
    public TokenResponse pinLogin(@Valid @RequestBody PinLoginRequest request, HttpServletResponse response) {
        var session = lock.pinLogin(request);
        cookies.write(response, session);
        return session.access();
    }
}
