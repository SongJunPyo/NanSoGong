package com.nansogong.service;

import com.nansogong.dto.ApprovalExecution;
import com.nansogong.dto.CouponConditionRequest;
import com.nansogong.dto.CouponPosSyncResponse;
import com.nansogong.dto.CouponValidateResponse;
import com.nansogong.exception.CouponException;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponPosSyncStatus;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.CouponRepository;
import jakarta.validation.Validator;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.annotation.Propagation;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/**
 * 승인한 쿠폰을 POS 에 반영하고 결과를 쿠폰 · 실행 상태로 남긴다 (구현-2-8 ②, #227 · #393 · UF-07 6~8 · UF-20). Spring 이 실행한다 (AI 작업이 아님).
 * 토스 POS 에는 쿠폰 등록 API 가 없어서, <b>우리 POS 플러그인이 쿠폰을 받아 가는 것</b>을 POS 반영으로 본다 (#393).
 * <ul>
 *   <li>보내기 직전 확인 (UF-19 · db.md "실행 직전 조건 변경"): PENDING 실행을 잡아(RUNNING) 운영 기간이 지나지 않았는지, 승인 때와 같은 현재 조건 재검증
 *       (대상 메뉴 판매 중지 · 삭제, 원가 · 마진, 제외 설정, 예산, 다른 쿠폰과 충돌 — 자기 쿠폰은 뺀다), POS 연동이 연결돼 있는지 본다.
 *       재검증 결과는 execution.scope_check 에 남긴다. 기간 만료 · 조건 변경은 다시 보내도 같아 재시도를 막고, 연동 끊김은 재시도를 허용한다</li>
 *   <li>통과하면 실행은 CHECKING(플러그인이 받아 가기를 기다림), 쿠폰은 PENDING(반영 대기) 그대로 둔다.
 *       POS 가 꺼져 있으면 켤 때까지 기다리므로 확인 횟수 · 직접 확인 안내는 쓰지 않는다</li>
 *   <li>쿠폰의 연동에 연결된 플러그인이 받아 가면(CouponPosPluginService) 받아 가는 그때 보내기 직전 확인을 한 번 더 하고(POS 가 꺼져 있던 사이 원가 · 조건이 바뀌었을 수 있다),
 *       통과하면 실행 SUCCEEDED · 쿠폰 SYNCED (pos_coupon_code = {@link #posCouponCode}), 막히면 보내기 직전 확인과 같은 실패</li>
 *   <li>보내기 직전 확인 중 서버가 멈춰 RUNNING 으로 남은 실행은 같은 트랜잭션에서 다시 시도할 수 있는 실패로 정리한다</li>
 *   <li>플러그인을 기다리는 사이 운영 기간이 끝난 쿠폰은 다시 보내도 같은 실패("기간 만료")로 정리한다</li>
 *   <li>결과 반영은 실행 행을 잠근 뒤 아직 RUNNING · CHECKING 일 때만 한다 (다른 회차 · 서버가 이미 끝냈으면 건너뛴다)</li>
 *   <li>재시도: 다시 보낼 만한 FAILED 만, 같은 실행으로 다시 확인한다</li>
 * </ul>
 * 결정(#227 "정해야 할 것"): 실행 방식은 스케줄 작업(CouponPosSyncJob, 1분마다).
 */
@Slf4j
@Service
public class CouponPosSyncService {

    static final int BATCH = 20;                                // 한 회차에 확인 · 정리 각각 최대 수
    /** RUNNING 인 채로 이만큼 지나면 서버가 멈춘 것으로 본다. 작업 잠금(CouponPosSyncJob lockAtMostFor 12분)보다 길어야 다른 서버가 아직 확인 중인 실행을 집지 않는다 */
    static final Duration STUCK_RUNNING = Duration.ofMinutes(15);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final String WAITING_PLUGIN = "POS 에서 난소공 플러그인이 쿠폰을 받아 가면 반영돼요. POS 를 켜 두면 자동으로 반영돼요";
    static final String CHECK_ERROR = "보내기 전 확인 중 오류가 났어요. 다시 시도해 주세요";
    static final String EXPIRED_WAITING = "POS 플러그인이 받아 가기 전에 운영 기간이 지났어요. 새로 추천받아 주세요";

    /** POS 플러그인 · 사용 기록(coupon_redemption.pos_coupon_code)에 쓰는 쿠폰 식별자 */
    public static String posCouponCode(Long couponId) {
        return "NSG-" + couponId;
    }

    private final ApprovalService approvalService;              // 실행 행은 에이전트 · 승인 쪽 service 로만
    private final IntegrationService integrationService;
    private final StoreService storeService;
    private final CouponSuggestService couponSuggestService;
    private final CouponRepository couponRepository;
    private final JsonMapper jsonMapper;
    private final Validator validator;
    private final TransactionTemplate tx;

    public CouponPosSyncService(ApprovalService approvalService, IntegrationService integrationService,
                                StoreService storeService, CouponSuggestService couponSuggestService, CouponRepository couponRepository,
                                JsonMapper jsonMapper, Validator validator, PlatformTransactionManager transactionManager) {
        this.approvalService = approvalService;
        this.integrationService = integrationService;
        this.storeService = storeService;
        this.couponSuggestService = couponSuggestService;
        this.couponRepository = couponRepository;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 한 회차: 반영 대기 쿠폰을 확인해 플러그인 대기로 넘기고, 멈춘 확인을 정리한다. @return 처리한 실행 수 */
    public int runOnce(Instant now) {
        return send(now) + check(now);
    }

    // ---- 보내기 직전 확인 → 플러그인 대기 ----

    int send(Instant now) {
        List<ApprovalExecution> tasks = approvalService.claimCouponCreates(BATCH, now);
        for (ApprovalExecution task : tasks) {
            try {
                tx.executeWithoutResult(s -> sendOne(task, now));
            } catch (RuntimeException e) {
                log.warn("쿠폰 POS 반영 전 확인 실패: executionId={} couponId={}", task.executionId(), task.couponId(), e);
                failRetryable(task, now);
            }
        }
        return tasks.size();
    }

    /** 보내기 직전 확인에서 막힘. retryable = 다시 보내 볼 만한지 */
    private record Blocked(String message, boolean retryable) {}

    private void sendOne(ApprovalExecution task, Instant now) {
        Blocked blocked = blockedReason(task, LocalDate.ofInstant(now, KST), now);
        if (blocked != null) {
            if (approvalService.failExecution(task.executionId(), blocked.message(), now, blocked.retryable())) {
                coupon(task).markFailed();
            }
            return;
        }
        approvalService.markExecutionChecking(task.executionId(), WAITING_PLUGIN);   // 쿠폰은 PENDING(반영 대기) 그대로
    }

    private void failRetryable(ApprovalExecution task, Instant now) {
        try {
            tx.executeWithoutResult(s -> {
                if (approvalService.failExecution(task.executionId(), CHECK_ERROR, now, true)) {
                    coupon(task).markFailed();
                }
            });
        } catch (RuntimeException e) {
            log.warn("쿠폰 POS 반영 실패를 남기지 못함: executionId={}", task.executionId(), e);
        }
    }

    /** 보내기 직전 확인. 보내도 되면 null */
    private Blocked blockedReason(ApprovalExecution task, LocalDate today, Instant now) {
        Coupon coupon = coupon(task);
        if (!coupon.isActive()) {
            return new Blocked("사장님이 종료하거나 새 버전으로 바꾼 쿠폰이에요", false);
        }
        if (coupon.getValidTo().isBefore(today)) {
            return new Blocked("운영 기간이 지나 POS 에 등록하지 않았어요. 새로 추천받아 주세요", false);
        }
        CouponValidateResponse scope = revalidate(task, coupon);
        if (scope == null) {
            approvalService.recordScopeCheck(task.executionId(), Map.of("checkedAt", now.toString(), "valid", false, "issues", List.of(),
                    "reason", "UNREADABLE_CONDITION"));
            return new Blocked("승인한 조건을 읽을 수 없어 POS 에 등록하지 않았어요. 새로 추천받아 승인해 주세요", false);
        }
        approvalService.recordScopeCheck(task.executionId(), scopeCheck(scope, now));
        if (!scope.valid()) {
            String first = scope.issues().isEmpty() ? "" : " (" + scope.issues().get(0).message() + ")";
            return new Blocked("승인한 뒤 조건이 바뀌어 POS 에 등록하지 않았어요" + first + ". 새로 추천받아 승인해 주세요", false);
        }
        boolean connected = integrationService.getConnections(coupon.getStoreId(), IntegrationProvider.TOSS_PLACE).stream()
                .anyMatch(c -> c.integrationId().equals(coupon.getIntegrationId()) && c.status() == IntegrationStatus.CONNECTED);
        if (!connected) {
            return new Blocked("POS 연동이 끊겨 등록하지 못했어요. POS 연동을 확인한 뒤 다시 시도해 주세요", true);
        }
        return null;
    }

    /** 실행 요청(승인한 조건 + couponId 등)을 조건으로 읽어 승인 때와 같은 재검증. 읽을 수 없으면 null */
    private CouponValidateResponse revalidate(ApprovalExecution task, Coupon coupon) {
        CouponConditionRequest condition;
        try {
            condition = jsonMapper.convertValue(task.requestBody(), CouponConditionRequest.class);
        } catch (RuntimeException e) {
            condition = null;
        }
        if (condition == null || !validator.validate(condition).isEmpty() || task.approvedBy() == null) {
            return null;
        }
        return couponSuggestService.revalidateApproved(task.approvedBy(), coupon.getStoreId(), condition, coupon.getId());
    }

    private static Map<String, Object> scopeCheck(CouponValidateResponse scope, Instant now) {
        Map<String, Object> result = new LinkedHashMap<>();
        result.put("checkedAt", now.toString());
        result.put("valid", scope.valid());
        result.put("issues", scope.issues().stream().map(i -> {
            Map<String, Object> issue = new LinkedHashMap<>();
            issue.put("code", i.code().name());
            issue.put("menuId", i.menuId());
            issue.put("message", i.message());
            return issue;
        }).toList());
        return result;
    }

    // ---- 멈춘 확인 · 기간이 지난 대기 정리 ----

    /**
     * ① 보내기 직전 확인 중 서버가 멈춰 RUNNING 으로 남은 실행 → 다시 시도할 수 있는 실패 (외부에 보낸 것이 없어 다시 확인하면 된다).
     * 실행과 쿠폰을 한 트랜잭션에서 바꿔, 확인을 통과하지 않은 실행이 플러그인 대기(CHECKING)로 남지 않게 한다.
     * ② 플러그인을 기다리는 사이 운영 기간이 끝난 쿠폰 → 다시 보내도 같은 실패
     */
    int check(Instant now) {
        LocalDate today = LocalDate.ofInstant(now, KST);
        Integer count = tx.execute(s -> {
            List<ApprovalExecution> stuck = approvalService.failStuckCouponCreates(now.minus(STUCK_RUNNING), BATCH, CHECK_ERROR, now);
            List<ApprovalExecution> expired = approvalService.failExpiredCouponCreateWaits(today, BATCH, EXPIRED_WAITING, now);
            stuck.forEach(task -> coupon(task).markFailed());
            expired.forEach(task -> coupon(task).markFailed());
            return stuck.size() + expired.size();
        });
        return count == null ? 0 : count;
    }

    // ---- POS 플러그인이 받아 감 (#393) ----

    /**
     * 이 연동의 플러그인이 쿠폰을 받아 갔다: 이 연동의 플러그인을 기다리던(실행 CHECKING) 쿠폰을 보내기 직전 확인을 한 번 더 한 뒤
     * 통과하면 SYNCED · 실행 SUCCEEDED, 막히면 보내기 직전 확인과 같은 실패. 다른 연동의 쿠폰은 건너뛴다 (그 연동의 POS 에는 안 나온다).
     * 부르는 쪽(CouponPosPluginService) 트랜잭션 안에서만. 실행을 잠근 뒤 아직 CHECKING 일 때만 바꾼다
     */
    @Transactional(propagation = Propagation.MANDATORY)
    public void markPickedUp(Long storeId, Long integrationId, LocalDate today, Instant now) {
        for (Coupon coupon : couponRepository.findByStoreIdAndValidToGreaterThanEqualOrderByValidFromAscIdAsc(storeId, today)) {
            if (!coupon.getIntegrationId().equals(integrationId)) continue;
            if (coupon.getPosSyncStatus() != CouponPosSyncStatus.PENDING && coupon.getPosSyncStatus() != CouponPosSyncStatus.CHECKING) continue;
            ApprovalExecution e = approvalService.couponCreateOf(storeId, coupon.getId()).orElse(null);
            if (e == null || e.status() != ExecutionStatus.CHECKING) continue;
            Blocked blocked = blockedReason(e, today, now);
            if (blocked != null) {
                if (approvalService.failExecution(e.executionId(), blocked.message(), now, blocked.retryable())) {
                    coupon.markFailed();
                }
                continue;
            }
            String code = posCouponCode(coupon.getId());
            if (approvalService.succeedExecution(e.executionId(), code, now)) {
                coupon.markSynced(code, now);
            }
        }
    }

    // ---- 화면 (사장님) ----

    /** POS 반영 결과 */
    public CouponPosSyncResponse status(Long memberId, Long storeId, Long couponId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> view(ownCoupon(storeId, couponId)));
    }

    /**
     * 재시도 (UF-20 4): 다시 보낼 만한 FAILED 만, 같은 실행으로 다음 회차에 다시 확인한다. 아니면 409 와 상태별 코드:
     * COUPON_POS_CHECKING(플러그인 대기 중) · COUPON_POS_ALREADY_SYNCED · COUPON_POS_ALREADY_PENDING ·
     * COUPON_POS_UNSUPPORTED(POS 미지원) · COUPON_POS_NOT_RETRYABLE(기간 만료 · 조건 변경 → 새로 추천)
     */
    public CouponPosSyncResponse retry(Long memberId, Long storeId, Long couponId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> {
            Coupon coupon = ownCoupon(storeId, couponId);
            ApprovalExecution e = execution(coupon);
            if (coupon.getPosSyncStatus() == CouponPosSyncStatus.UNSUPPORTED) {
                throw conflict("COUPON_POS_UNSUPPORTED", "POS 가 지원하지 않는 조건이라 다시 보내도 같아요. 조건을 바꿔 새로 추천받아 주세요");
            }
            switch (e.status()) {
                case CHECKING, RUNNING -> throw conflict("COUPON_POS_CHECKING", "POS 플러그인이 쿠폰을 받아 가기를 기다리고 있어요. POS 를 켜 두면 자동으로 반영돼요");
                case SUCCEEDED -> throw conflict("COUPON_POS_ALREADY_SYNCED", "이미 POS 에 등록된 쿠폰이에요");
                case PENDING -> throw conflict("COUPON_POS_ALREADY_PENDING", "이미 POS 등록을 기다리고 있어요");
                case FAILED -> {
                    if (!e.retryable()) {
                        throw conflict("COUPON_POS_NOT_RETRYABLE", "다시 보내도 같은 이유로 실패해요. " + (e.errorMsg() == null ? "새로 추천받아 주세요" : e.errorMsg()));
                    }
                }
                default -> throw conflict("COUPON_POS_NOT_RETRYABLE", "다시 시도할 수 없는 상태예요");
            }
            approvalService.retryCouponCreate(storeId, couponId);   // 잠근 뒤 다시 확인 (그사이 바뀌었으면 409)
            coupon.markPending();
            return view(coupon);
        });
    }

    private CouponPosSyncResponse view(Coupon coupon) {
        ApprovalExecution e = approvalService.couponCreateOf(coupon.getStoreId(), coupon.getId()).orElse(null);
        boolean retryable = coupon.getPosSyncStatus() == CouponPosSyncStatus.FAILED && e != null && e.status() == ExecutionStatus.FAILED && e.retryable();
        return new CouponPosSyncResponse(coupon.getId(), coupon.getName(), coupon.getValidFrom(), coupon.getValidTo(), coupon.getPosSyncStatus(),
                coupon.getPosCouponCode(), coupon.getPosSyncedAt(), e == null ? null : e.status(), e == null ? null : e.errorMsg(),
                e == null ? null : e.executedAt(), retryable);
    }

    private ApprovalExecution execution(Coupon coupon) {
        return approvalService.couponCreateOf(coupon.getStoreId(), coupon.getId())
                .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "COUPON_POS_SYNC_NOT_FOUND", "POS 등록 요청을 찾을 수 없어요"));
    }

    private Coupon ownCoupon(Long storeId, Long couponId) {
        return couponRepository.findById(couponId).filter(c -> c.getStoreId().equals(storeId))
                .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
    }

    private Coupon coupon(ApprovalExecution task) {
        return couponRepository.findById(task.couponId()).orElseThrow();
    }

    private static CouponException conflict(String code, String message) {
        return new CouponException(HttpStatus.CONFLICT, code, message);
    }
}
