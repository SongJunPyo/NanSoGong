package com.nansogong.service;

import com.nansogong.dto.CouponManageRequest;
import com.nansogong.dto.CouponManageResponse;
import com.nansogong.dto.CouponResponse;
import com.nansogong.exception.CouponEditRejectedException;
import com.nansogong.exception.CouponException;
import com.nansogong.model.Coupon;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.CouponRepository;
import lombok.RequiredArgsConstructor;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Clock;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;

/** 사장님의 최종 확인 뒤 수정은 새 버전으로, 취소는 원 쿠폰의 종료로 기록한다. */
@Service
@RequiredArgsConstructor
public class CouponManageService {
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    private final StoreService stores;
    private final CouponRepository coupons;
    private final CouponSuggestService validation;
    private final ApprovalService approvals;
    private final IntegrationService integrations;
    private final JsonMapper json;
    private final Clock clock = Clock.systemUTC();

    public record Revised(CouponManageResponse response, boolean created) {}

    @Transactional(readOnly = true)
    public CouponManageResponse get(Long memberId, Long storeId, Long couponId) {
        stores.checkOwner(memberId, storeId);
        return response(owned(storeId, couponId));
    }

    @Transactional
    public Revised revise(Long memberId, Long storeId, Long couponId, String requestKey, CouponManageRequest request) {
        stores.checkOwner(memberId, storeId);
        if (requestKey == null || requestKey.isBlank() || requestKey.length() > 100) throw error(HttpStatus.BAD_REQUEST, "COUPON_REQUEST_KEY_INVALID", "수정 요청 번호를 확인해 주세요");
        // AI 승인도 같은 매장 잠금을 사용하여 예산·기간 검증과 저장 사이 다른 쿠폰이 끼어들지 않는다.
        coupons.lockOwnerRequest(storeId, "manage");
        Coupon previous = lock(storeId, couponId);
        String workflow = "owner-edit:" + hash(storeId + ":" + couponId + ":" + requestKey).substring(0, 52);
        String fingerprint = hash(json.writeValueAsString(request));
        var repeated = coupons.findByWorkflowKey(workflow);
        if (repeated.isPresent()) {
            if (!fingerprint.equals(repeated.get().getRequestFingerprint())) throw error(HttpStatus.CONFLICT, "COUPON_REQUEST_KEY_REUSED", "같은 요청 번호로 다른 조건을 저장할 수 없어요");
            return new Revised(response(repeated.get()), false);
        }
        requireActive(previous);
        if (previous.getRevision() != request.expectedRevision()) throw error(HttpStatus.CONFLICT, "COUPON_VERSION_CHANGED", "쿠폰이 바뀌었어요. 최신 내용을 다시 확인해 주세요");
        boolean connected = integrations.getConnections(storeId, IntegrationProvider.TOSS_PLACE).stream()
                .anyMatch(item -> item.integrationId().equals(previous.getIntegrationId()) && item.status() == IntegrationStatus.CONNECTED);
        if (!connected) throw error(HttpStatus.CONFLICT, "COUPON_POS_NOT_CONNECTED", "이 쿠폰의 POS 연동을 다시 연결해 주세요");
        var checked = validation.validateReplacement(memberId, storeId, request.condition(), previous.getId());
        if (!checked.valid()) throw new CouponEditRejectedException(checked, "수정 조건을 저장하지 않았어요. 표시된 항목을 확인해 주세요");
        Map<String, Object> condition = json.convertValue(request.condition(), new TypeReference<>() {});
        condition.put("maxDiscountAmount", checked.calculated().maxDiscountAmount());
        Map<String, Object> scope = new LinkedHashMap<>();
        scope.put("operation", "COUPON_REVISE"); scope.put("previousCouponId", couponId); scope.put("condition", condition);
        var approval = approvals.recordOwnerCoupon(storeId, memberId, scope, request.reason());
        var c = request.condition();
        Coupon next = Coupon.approved(storeId, approval.approvalId(), previous.getIntegrationId(), c.name(), json.writeValueAsString(condition),
                c.validFrom(), c.validTo(), c.issueQty(), c.usageLimitQty(), workflow);
        next.ownerVersion("OWNER", previous, fingerprint);
        coupons.save(next);
        previous.stop(true, Instant.now(clock));
        Map<String, Object> body = new LinkedHashMap<>(condition);
        body.put("couponId", next.getId()); body.put("integrationId", next.getIntegrationId());
        approvals.createCouponExecution(storeId, approval.approvalId(), next.getId(), "COUPON_CREATE:" + workflow, body);
        return new Revised(response(next), true);
    }

    @Transactional
    public CouponResponse cancel(Long memberId, Long storeId, Long couponId) {
        stores.checkOwner(memberId, storeId);
        coupons.lockOwnerRequest(storeId, "manage");
        Coupon coupon = lock(storeId, couponId);
        if ("STOPPED".equals(coupon.getManagementStatus())) return CouponResponse.from(coupon);
        if (!coupon.isActive()) throw error(HttpStatus.CONFLICT, "COUPON_ALREADY_REPLACED", "새 버전으로 바뀐 쿠폰이에요. 현재 쿠폰을 선택해 주세요");
        approvals.recordOwnerCoupon(storeId, memberId, Map.of("operation", "COUPON_CANCEL", "couponId", couponId,
                "conditions", conditions(coupon)), "사장님 쿠폰 취소 확인");
        coupon.stop(false, Instant.now(clock));
        return CouponResponse.from(coupon);
    }

    private void requireActive(Coupon coupon) {
        if (!coupon.isActive() || coupon.getValidTo().isBefore(LocalDate.now(clock.withZone(KST))))
            throw error(HttpStatus.CONFLICT, "COUPON_NOT_EDITABLE", "취소·대체되었거나 기간이 끝난 쿠폰은 수정할 수 없어요");
    }

    private Coupon lock(Long storeId, Long id) {
        return coupons.lockOwned(id, storeId).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
    }
    private Coupon owned(Long storeId, Long id) {
        return coupons.findByIdAndStoreId(id, storeId).orElseThrow(() -> error(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
    }
    private Map<String, Object> conditions(Coupon coupon) {
        try { return json.readValue(coupon.getConditions(), new TypeReference<>() {}); }
        catch (RuntimeException ignored) { return Map.of(); }
    }
    private CouponManageResponse response(Coupon coupon) {
        coupons.flush();
        return new CouponManageResponse(CouponResponse.from(coupon), conditions(coupon), coupons.history(coupon.getId(), coupon.getStoreId()).stream().map(CouponResponse::from).toList());
    }
    private static CouponException error(HttpStatus status, String code, String message) { return new CouponException(status, code, message); }
    private static String hash(String value) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(value.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException impossible) { throw new IllegalStateException(impossible); }
    }
}
