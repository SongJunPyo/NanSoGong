package com.nansogong.controller;

import com.nansogong.dto.PosPluginCaller;
import com.nansogong.dto.PosPluginCouponCartRequest;
import com.nansogong.dto.PosPluginCouponReleaseRequest;
import com.nansogong.dto.PosPluginCouponResponse;
import com.nansogong.dto.PosPluginCouponUseRequest;
import com.nansogong.dto.PosPluginCouponUseResponse;
import com.nansogong.dto.PosPluginCouponsResponse;
import com.nansogong.exception.CouponException;
import com.nansogong.service.CouponPosPluginService;
import io.swagger.v3.oas.annotations.Operation;
import jakarta.validation.Validator;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.ResponseStatus;
import org.springframework.web.bind.annotation.RestController;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.time.Instant;

/**
 * 토스 POS 플러그인 쿠폰 (#393). 로그인 대신 연동마다 발급한 X-Plugin-Key 헤더로 확인하고(SecurityConfig · PosPluginKeyFilter),
 * 매장은 그 키의 연동으로 정한다. 본문 merchantId 가 그 연동의 가맹점과 다르면 403 PLUGIN_KEY_MISMATCH.
 * 플러그인 http.post 가 문자열 본문을 JSON 문자열로 한 번 더 감싸 보내는 일이 있어(2026-12-03 POS 시험), 본문이 JSON 문자열이면 한 번 더 푼다.
 * 모양 · 순서: contracts/pos-plugin/README.md
 */
@RestController
@RequestMapping("/api/pos-plugin/coupons")
@RequiredArgsConstructor
public class PosPluginCouponController {

    private final CouponPosPluginService service;
    private final JsonMapper jsonMapper;
    private final Validator validator;

    @PostMapping("/applicable")
    @Operation(summary = "장바구니에 쓸 수 있는 쿠폰",
            description = "지금(한국 시간) 이 장바구니에 쓸 수 있는 쿠폰과 할인액, 할인 큰 순. 플러그인을 기다리던 쿠폰은 이때 POS 반영 완료(SYNCED)가 된다. "
                    + "키를 발급한 연동과 다른 merchantId 는 403 PLUGIN_KEY_MISMATCH.")
    public PosPluginCouponsResponse applicable(@AuthenticationPrincipal PosPluginCaller caller, @RequestBody JsonNode body) {
        return service.applicable(caller, read(body, PosPluginCouponCartRequest.class), Instant.now());
    }

    @PostMapping("/apply")
    @Operation(summary = "쿠폰 할인 확정",
            description = "직원이 고른 쿠폰(couponId)의 할인을 지금 장바구니로 다시 계산하고 사용 한도 1회분을 5분 동안 잡는다(holdId). "
                    + "그사이 쓸 수 없게 됐거나 한도가 다 잡혔으면 409 COUPON_NOT_APPLICABLE.")
    public PosPluginCouponResponse apply(@AuthenticationPrincipal PosPluginCaller caller, @RequestBody JsonNode body) {
        return service.apply(caller, read(body, PosPluginCouponCartRequest.class), Instant.now());
    }

    @PostMapping("/use")
    @Operation(summary = "쿠폰 사용 기록",
            description = "플러그인이 쿠폰 할인 주문(order.add)을 만든 뒤 부른다. 할인액은 /apply 가 잡아 둔 값으로 기록한다. "
                    + "같은 토스 주문은 한 번만 기록한다 (다시 보내면 recorded=false, 200).")
    public PosPluginCouponUseResponse use(@AuthenticationPrincipal PosPluginCaller caller, @RequestBody JsonNode body) {
        return service.use(caller, read(body, PosPluginCouponUseRequest.class), Instant.now());
    }

    @PostMapping("/release")
    @ResponseStatus(HttpStatus.NO_CONTENT)
    @Operation(summary = "쿠폰 적용 취소",
            description = "할인 주문을 만들지 못했을 때 /apply 가 잡은 한도를 푼다. 다시 보내도 같다. 이미 사용으로 기록된 예약이면 409 HOLD_ALREADY_USED.")
    public void release(@AuthenticationPrincipal PosPluginCaller caller, @RequestBody JsonNode body) {
        service.release(caller, read(body, PosPluginCouponReleaseRequest.class), Instant.now());
    }

    private <T> T read(JsonNode body, Class<T> type) {
        T value;
        try {
            JsonNode node = body != null && body.isString() ? jsonMapper.readTree(body.asString()) : body;
            value = node == null || !node.isObject() ? null : jsonMapper.treeToValue(node, type);
        } catch (RuntimeException e) {
            value = null;
        }
        if (value == null) {
            throw new CouponException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "요청 본문을 읽을 수 없어요");
        }
        var violation = validator.validate(value).stream().findFirst();
        if (violation.isPresent()) {
            throw new CouponException(HttpStatus.BAD_REQUEST, "INVALID_REQUEST", "입력값을 확인해 주세요: " + violation.get().getPropertyPath());
        }
        return value;
    }
}
