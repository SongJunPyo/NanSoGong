package com.nansogong.controller;

import com.nansogong.common.LoginMember;
import com.nansogong.dto.CouponManageRequest;
import com.nansogong.dto.CouponManageResponse;
import com.nansogong.dto.CouponResponse;
import com.nansogong.service.CouponManageService;
import jakarta.validation.Valid;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.oauth2.jwt.Jwt;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PathVariable;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestBody;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/stores/{storeId}/coupons/{couponId}")
@RequiredArgsConstructor
public class CouponManageController {
    private final CouponManageService service;

    @GetMapping("/management")
    public CouponManageResponse get(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId) {
        return service.get(LoginMember.id(jwt), storeId, couponId);
    }

    @PostMapping("/revisions")
    public ResponseEntity<CouponManageResponse> revise(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId,
                                        @RequestHeader("Idempotency-Key") String key, @Valid @RequestBody CouponManageRequest request) {
        var revised = service.revise(LoginMember.id(jwt), storeId, couponId, key, request);
        return ResponseEntity.status(revised.created() ? HttpStatus.CREATED : HttpStatus.OK).body(revised.response());
    }

    @PostMapping("/cancellations")
    public CouponResponse cancel(@AuthenticationPrincipal Jwt jwt, @PathVariable Long storeId, @PathVariable Long couponId) {
        return service.cancel(LoginMember.id(jwt), storeId, couponId);
    }
}
