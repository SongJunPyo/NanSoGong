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
 * 승인한 쿠폰을 POS 에 등록하고 결과를 쿠폰 · 실행 상태로 남긴다 (구현-2-8 ②, #227 · UF-07 6~8 · UF-20). POS 등록은 Spring 이 실행한다 (AI 작업이 아님).
 * <ul>
 *   <li>보내기: PENDING 실행을 잡아(RUNNING) 커밋한 뒤 POS 를 부르고, 결과를 다른 트랜잭션에서 반영한다 (외부 호출 동안 DB 를 잠그지 않는다)</li>
 *   <li>보내기 직전 확인 (UF-19 · db.md "실행 직전 조건 변경"): 운영 기간이 지나지 않았는지, 승인 때와 같은 현재 조건 재검증
 *       (대상 메뉴 판매 중지 · 삭제, 원가 · 마진, 제외 설정, 예산, 다른 쿠폰과 충돌 — 자기 쿠폰은 뺀다), POS 연동이 연결돼 있는지.
 *       재검증 결과는 execution.scope_check 에 남긴다. 기간 만료 · 조건 변경은 다시 보내도 같아 재시도를 막고, 연동 끊김은 재시도를 허용한다</li>
 *   <li>결과: 등록 → SYNCED · SUCCEEDED / 422 미지원 → UNSUPPORTED · FAILED / 그 밖의 4xx → FAILED / 시간 초과 · 연결 끊김 · 5xx → CHECKING</li>
 *   <li>CHECKING 은 1분마다 같은 키로 POS 에 조회해 SYNCED · FAILED 로 정리한다. <b>확인 전에는 다시 등록하지 않는다</b>.
 *       MAX_CHECKS 번 조회해도 모르면 자동 확인을 멈추고 "POS 에서 직접 확인" 으로 안내한다. 사장님이 "다시 확인"하면 횟수를 0 으로 돌린다</li>
 *   <li>결과 반영은 실행 행을 잠근 뒤 아직 RUNNING · CHECKING 일 때만 한다 (다른 회차 · 서버가 이미 끝냈으면 건너뛴다)</li>
 *   <li>재시도: 다시 보낼 만한 FAILED 만, 같은 실행 · 같은 Idempotency-Key 로 다시 보낸다 (POS 가 같은 키는 한 번만 등록)</li>
 * </ul>
 * 결정(#227 "정해야 할 것"): 실행 방식은 스케줄 작업(CouponPosSyncJob, 1분마다), 확인은 1분 간격 최대 10회.
 */
@Slf4j
@Service
public class CouponPosSyncService {

    static final int BATCH = 20;                                // 한 회차에 보내기 · 확인 각각 최대 수
    static final int MAX_CHECKS = 10;                           // CHECKING 조회 최대 횟수 (1분 간격 → 약 10분)
    static final Duration CHECK_INTERVAL = Duration.ofMinutes(1);
    /**
     * RUNNING 인 채로 이만큼 지나면 서버가 멈춘 것으로 보고 확인한다. 한 회차 최대 시간(보내기 · 조회 각 20건 × 연결 3초 + 응답 10초 ≈ 9분)과
     * 작업 잠금(CouponPosSyncJob lockAtMostFor 12분)보다 길어야 다른 서버가 아직 보내는 중인 실행을 집지 않는다
     */
    static final Duration STUCK_RUNNING = Duration.ofMinutes(15);
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final String MANUAL_CHECK = "POS 에서 등록 여부를 확인하지 못했어요. POS 에서 이 쿠폰이 등록됐는지 직접 확인하거나, 잠시 뒤 다시 확인해 주세요";

    private final ApprovalService approvalService;              // 실행 행은 에이전트 · 승인 쪽 service 로만
    private final PosCouponClient posCouponClient;               // POS 호출은 연동 쪽 client
    private final IntegrationService integrationService;
    private final StoreService storeService;
    private final CouponSuggestService couponSuggestService;
    private final CouponRepository couponRepository;
    private final JsonMapper jsonMapper;
    private final Validator validator;
    private final TransactionTemplate tx;

    public CouponPosSyncService(ApprovalService approvalService, PosCouponClient posCouponClient, IntegrationService integrationService,
                                StoreService storeService, CouponSuggestService couponSuggestService, CouponRepository couponRepository,
                                JsonMapper jsonMapper, Validator validator, PlatformTransactionManager transactionManager) {
        this.approvalService = approvalService;
        this.posCouponClient = posCouponClient;
        this.integrationService = integrationService;
        this.storeService = storeService;
        this.couponSuggestService = couponSuggestService;
        this.couponRepository = couponRepository;
        this.jsonMapper = jsonMapper;
        this.validator = validator;
        this.tx = new TransactionTemplate(transactionManager);
    }

    /** 한 회차: 보낼 것을 보내고, 결과를 모르는 것을 확인한다. @return 처리한 실행 수 */
    public int runOnce(Instant now) {
        return send(now) + check(now);
    }

    // ---- 보내기 ----

    int send(Instant now) {
        List<ApprovalExecution> tasks = approvalService.claimCouponCreates(BATCH, now);
        for (ApprovalExecution task : tasks) {
            try {
                sendOne(task, now);
            } catch (RuntimeException e) {
                // 결과 반영 중 오류: 보냈는지 모르므로 확인 대상으로 둔다 (다시 등록하지 않는다)
                log.warn("쿠폰 POS 등록 결과 반영 실패: executionId={} couponId={}", task.executionId(), task.couponId(), e);
                tx.executeWithoutResult(s -> {
                    if (approvalService.markExecutionChecking(task.executionId(), "등록 결과를 반영하지 못해 확인하고 있어요")) {
                        coupon(task).markChecking();
                    }
                });
            }
        }
        return tasks.size();
    }

    /** 보내기 직전 확인에서 막힘. retryable = 다시 보내 볼 만한지 */
    private record Blocked(String message, boolean retryable) {}

    private void sendOne(ApprovalExecution task, Instant now) {
        Blocked blocked = tx.execute(s -> blockedReason(task, LocalDate.ofInstant(now, KST), now));
        if (blocked != null) {
            tx.executeWithoutResult(s -> {
                if (approvalService.failExecution(task.executionId(), blocked.message(), now, blocked.retryable())) {
                    coupon(task).markFailed();
                }
            });
            return;
        }
        PosCouponClient.Result result = posCouponClient.register(task.requestBody(), task.idempotencyKey());
        tx.executeWithoutResult(s -> apply(task, result, now));
    }

    /** 보내기 직전 확인. 보내도 되면 null */
    private Blocked blockedReason(ApprovalExecution task, LocalDate today, Instant now) {
        Coupon coupon = coupon(task);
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

    private void apply(ApprovalExecution task, PosCouponClient.Result result, Instant now) {
        boolean applied = switch (result.outcome()) {
            case REGISTERED -> approvalService.succeedExecution(task.executionId(), result.posCouponId(), now);
            // 4xx 뒤 재시도는 같은 본문 · 같은 키로 보낸다. 실제 POS 가 키별 응답을 저장해 두면 같은 4xx 가 반복될 수 있다 (연동 검증에서 확인)
            case UNSUPPORTED, REJECTED, NOT_FOUND -> approvalService.failExecution(task.executionId(), result.message(), now,
                    result.outcome() != PosCouponClient.Outcome.UNSUPPORTED);
            case UNKNOWN -> approvalService.markExecutionChecking(task.executionId(), result.message());
        };
        if (!applied) {
            log.info("이미 다른 회차가 정리한 쿠폰 POS 등록이라 결과를 반영하지 않음: executionId={}", task.executionId());
            return;
        }
        Coupon coupon = coupon(task);
        switch (result.outcome()) {
            case REGISTERED -> coupon.markSynced(result.posCouponId(), now);
            case UNSUPPORTED -> coupon.markUnsupported();
            case REJECTED, NOT_FOUND -> coupon.markFailed();
            case UNKNOWN -> coupon.markChecking();
        }
    }

    // ---- 결과 확인 (CHECKING) ----

    int check(Instant now) {
        List<ApprovalExecution> tasks = approvalService.couponCreatesToCheck(now.minus(CHECK_INTERVAL), now.minus(STUCK_RUNNING), MAX_CHECKS, BATCH);
        for (ApprovalExecution task : tasks) {
            try {
                tx.executeWithoutResult(s -> coupon(task).markChecking());   // 멈춘 RUNNING 이었으면 쿠폰도 확인 중으로
                PosCouponClient.Result found = posCouponClient.find(task.idempotencyKey());
                tx.executeWithoutResult(s -> resolve(task, found, now));
            } catch (RuntimeException e) {
                // 조회 · 반영 중 오류도 한 번 확인한 것으로 센다 (DB 오류가 계속돼도 한도 없이 매분 조회하지 않게)
                log.warn("쿠폰 POS 등록 확인 실패: executionId={} couponId={}", task.executionId(), task.couponId(), e);
                countCheck(task, now, "등록 여부를 확인하는 중 오류가 났어요");
            }
        }
        return tasks.size();
    }

    private void resolve(ApprovalExecution task, PosCouponClient.Result found, Instant now) {
        switch (found.outcome()) {
            case REGISTERED -> {
                if (approvalService.succeedExecution(task.executionId(), found.posCouponId(), now)) {
                    coupon(task).markSynced(found.posCouponId(), now);
                }
            }
            case NOT_FOUND -> {
                if (approvalService.failExecution(task.executionId(), "POS 에 등록되지 않았어요. 다시 시도할 수 있어요", now, true)) {
                    coupon(task).markFailed();
                }
            }
            default -> countCheck(task, now, found.message());
        }
    }

    /** 아직 모름: 조회 횟수를 세고, 한도에 닿으면 자동 확인을 멈추고 직접 확인을 안내한다 (다시 등록하지 않는다) */
    private void countCheck(ApprovalExecution task, Instant now, String message) {
        boolean last = task.checkCount() + 1 >= MAX_CHECKS;
        try {
            tx.executeWithoutResult(s -> approvalService.recordExecutionCheck(task.executionId(), now, last ? MANUAL_CHECK : message));
        } catch (RuntimeException e) {
            log.warn("쿠폰 POS 확인 횟수를 남기지 못함: executionId={}", task.executionId(), e);
        }
    }

    // ---- 화면 (사장님) ----

    /** POS 반영 결과 */
    public CouponPosSyncResponse status(Long memberId, Long storeId, Long couponId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> view(ownCoupon(storeId, couponId)));
    }

    /**
     * 재시도 (UF-20 4): 다시 보낼 만한 FAILED 만, 같은 실행 · 같은 키로 다시 보낸다 (다음 회차에 보낸다). 아니면 409 와 상태별 코드:
     * COUPON_POS_CHECKING(결과 확인 중 → 다시 확인) · COUPON_POS_ALREADY_SYNCED · COUPON_POS_ALREADY_PENDING ·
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
                case CHECKING, RUNNING -> throw conflict("COUPON_POS_CHECKING", "POS 등록 결과를 확인하는 중이에요. 확인이 끝난 뒤 다시 시도해 주세요");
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

    /**
     * 다시 확인 (UF-20 4): 결과를 모르는(CHECKING) 등록을 다음 회차에 다시 조회한다. 조회 횟수를 0 으로 돌려,
     * 자동 확인을 멈춘 뒤(POS 가 오래 응답하지 않다가 살아남)에도 빠져나올 수 있다. CHECKING 이 아니면 409 COUPON_POS_NOT_CHECKING
     */
    public CouponPosSyncResponse recheck(Long memberId, Long storeId, Long couponId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> {
            Coupon coupon = ownCoupon(storeId, couponId);
            if (execution(coupon).status() != ExecutionStatus.CHECKING) {
                throw conflict("COUPON_POS_NOT_CHECKING", "결과를 확인 중인 쿠폰이 아니에요");
            }
            approvalService.recheckCouponCreate(storeId, couponId);
            return view(coupon);
        });
    }

    private CouponPosSyncResponse view(Coupon coupon) {
        ApprovalExecution e = approvalService.couponCreateOf(coupon.getStoreId(), coupon.getId()).orElse(null);
        boolean manual = e != null && e.status() == ExecutionStatus.CHECKING && e.checkCount() >= MAX_CHECKS;
        boolean retryable = coupon.getPosSyncStatus() == CouponPosSyncStatus.FAILED && e != null && e.status() == ExecutionStatus.FAILED && e.retryable();
        return new CouponPosSyncResponse(coupon.getId(), coupon.getName(), coupon.getValidFrom(), coupon.getValidTo(), coupon.getPosSyncStatus(),
                coupon.getPosCouponCode(), coupon.getPosSyncedAt(), e == null ? null : e.status(), e == null ? null : e.errorMsg(),
                e == null ? 0 : e.checkCount(), manual, e == null ? null : e.executedAt(), e == null ? null : e.lastCheckedAt(), retryable,
                e != null && e.status() == ExecutionStatus.CHECKING);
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
