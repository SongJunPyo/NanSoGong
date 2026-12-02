package com.nansogong.service;

import com.nansogong.dto.ApprovalExecution;
import com.nansogong.dto.CouponPosSyncResponse;
import com.nansogong.exception.CouponException;
import com.nansogong.model.Coupon;
import com.nansogong.model.CouponPosSyncStatus;
import com.nansogong.model.ExecutionStatus;
import com.nansogong.model.IntegrationProvider;
import com.nansogong.model.IntegrationStatus;
import com.nansogong.repository.CouponRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.Objects;

/**
 * 승인한 쿠폰을 POS 에 등록하고 결과를 쿠폰 · 실행 상태로 남긴다 (구현-2-8 ②, #227 · UF-07 6~8 · UF-20). POS 등록은 Spring 이 실행한다 (AI 작업이 아님).
 * <ul>
 *   <li>보내기: PENDING 실행을 잡아(RUNNING) 커밋한 뒤 POS 를 부르고, 결과를 다른 트랜잭션에서 반영한다 (외부 호출 동안 DB 를 잠그지 않는다)</li>
 *   <li>보내기 직전 확인: 쿠폰 · 승인 범위(이름 · 기간)가 실행 요청과 같은지, 운영 기간이 지나지 않았는지, POS 연동이 아직 연결돼 있는지. 아니면 보내지 않고 실패</li>
 *   <li>결과: 등록 → SYNCED · SUCCEEDED / 422 미지원 → UNSUPPORTED · FAILED / 그 밖의 4xx → FAILED / 시간 초과 · 연결 끊김 · 5xx → CHECKING</li>
 *   <li>CHECKING 은 1분마다 같은 키로 POS 에 조회해 SYNCED · FAILED 로 정리한다. <b>확인 전에는 다시 등록하지 않는다</b>.
 *       MAX_CHECKS 번 조회해도 모르면 자동 확인을 멈추고 "POS 에서 직접 확인" 으로 안내한다</li>
 *   <li>재시도: FAILED 만, 같은 실행 · 같은 Idempotency-Key 로 다시 보낸다 (POS 가 같은 키는 한 번만 등록)</li>
 * </ul>
 * 결정(#227 "정해야 할 것"): 실행 방식은 스케줄 작업(CouponPosSyncJob, 1분마다), 확인은 1분 간격 최대 10회.
 */
@Slf4j
@Service
public class CouponPosSyncService {

    static final int BATCH = 20;                                // 한 회차에 보내기 · 확인 각각 최대 수
    static final int MAX_CHECKS = 10;                           // CHECKING 조회 최대 횟수 (1분 간격 → 약 10분)
    static final Duration CHECK_INTERVAL = Duration.ofMinutes(1);
    static final Duration STUCK_RUNNING = Duration.ofMinutes(5);   // RUNNING 인 채로 이만큼 지나면 서버가 멈춘 것으로 보고 확인한다
    private static final ZoneId KST = ZoneId.of("Asia/Seoul");
    static final String MANUAL_CHECK = "POS 에서 등록 여부를 확인하지 못했어요. POS 에서 이 쿠폰이 등록됐는지 직접 확인해 주세요";

    private final ApprovalService approvalService;              // 실행 행은 에이전트 · 승인 쪽 service 로만
    private final PosCouponClient posCouponClient;               // POS 호출은 연동 쪽 client
    private final IntegrationService integrationService;
    private final StoreService storeService;
    private final CouponRepository couponRepository;
    private final TransactionTemplate tx;

    public CouponPosSyncService(ApprovalService approvalService, PosCouponClient posCouponClient, IntegrationService integrationService,
                                StoreService storeService, CouponRepository couponRepository, PlatformTransactionManager transactionManager) {
        this.approvalService = approvalService;
        this.posCouponClient = posCouponClient;
        this.integrationService = integrationService;
        this.storeService = storeService;
        this.couponRepository = couponRepository;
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
                    approvalService.markExecutionChecking(task.executionId(), "등록 결과를 반영하지 못해 확인하고 있어요");
                    coupon(task).markChecking();
                });
            }
        }
        return tasks.size();
    }

    private void sendOne(ApprovalExecution task, Instant now) {
        String blocked = tx.execute(s -> blockedReason(task, LocalDate.ofInstant(now, KST)));
        if (blocked != null) {
            tx.executeWithoutResult(s -> {
                approvalService.failExecution(task.executionId(), blocked, now);
                coupon(task).markFailed();
            });
            return;
        }
        PosCouponClient.Result result = posCouponClient.register(task.requestBody(), task.idempotencyKey());
        tx.executeWithoutResult(s -> apply(task, result, now));
    }

    /** 보내기 직전 확인 (UF-19 · ai.md 외부 실행 조건). 보내도 되면 null */
    private String blockedReason(ApprovalExecution task, LocalDate today) {
        Coupon coupon = coupon(task);
        Map<String, Object> body = task.requestBody();
        if (!Objects.equals(String.valueOf(body.get("name")), coupon.getName())
                || !Objects.equals(String.valueOf(body.get("validFrom")), coupon.getValidFrom().toString())
                || !Objects.equals(String.valueOf(body.get("validTo")), coupon.getValidTo().toString())) {
            return "승인한 조건과 등록할 조건이 달라 등록하지 않았어요. 새로 추천받아 승인해 주세요";
        }
        if (coupon.getValidTo().isBefore(today)) {
            return "운영 기간이 지나 POS 에 등록하지 않았어요. 새로 추천받아 주세요";
        }
        boolean connected = integrationService.getConnections(coupon.getStoreId(), IntegrationProvider.TOSS_PLACE).stream()
                .anyMatch(c -> c.integrationId().equals(coupon.getIntegrationId()) && c.status() == IntegrationStatus.CONNECTED);
        if (!connected) {
            return "POS 연동이 끊겨 등록하지 못했어요. POS 연동을 확인한 뒤 다시 시도해 주세요";
        }
        return null;
    }

    private void apply(ApprovalExecution task, PosCouponClient.Result result, Instant now) {
        Coupon coupon = coupon(task);
        switch (result.outcome()) {
            case REGISTERED -> {
                approvalService.succeedExecution(task.executionId(), result.posCouponId(), now);
                coupon.markSynced(result.posCouponId(), now);
            }
            case UNSUPPORTED -> {
                approvalService.failExecution(task.executionId(), result.message(), now);
                coupon.markUnsupported();
            }
            case REJECTED, NOT_FOUND -> {
                approvalService.failExecution(task.executionId(), result.message(), now);
                coupon.markFailed();
            }
            case UNKNOWN -> {
                approvalService.markExecutionChecking(task.executionId(), result.message());
                coupon.markChecking();
            }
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
                log.warn("쿠폰 POS 등록 확인 실패: executionId={} couponId={}", task.executionId(), task.couponId(), e);
            }
        }
        return tasks.size();
    }

    private void resolve(ApprovalExecution task, PosCouponClient.Result found, Instant now) {
        Coupon coupon = coupon(task);
        switch (found.outcome()) {
            case REGISTERED -> {
                approvalService.succeedExecution(task.executionId(), found.posCouponId(), now);
                coupon.markSynced(found.posCouponId(), now);
            }
            case NOT_FOUND -> {
                approvalService.failExecution(task.executionId(), "POS 에 등록되지 않았어요. 다시 시도할 수 있어요", now);
                coupon.markFailed();
            }
            default -> {
                // 아직 모름: 조회 횟수를 세고, 한도에 닿으면 자동 확인을 멈추고 직접 확인을 안내한다 (다시 등록하지 않는다)
                boolean last = task.checkCount() + 1 >= MAX_CHECKS;
                approvalService.recordExecutionCheck(task.executionId(), now, last ? MANUAL_CHECK : found.message());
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
     * 재시도 (UF-20 4): FAILED 만, 같은 실행 · 같은 키로 다시 보낸다 (다음 회차에 보낸다).
     * CHECKING 은 409("결과를 확인하는 중이에요"), SYNCED · PENDING 은 409, UNSUPPORTED 는 같은 조건으로는 풀리지 않아 409
     */
    public CouponPosSyncResponse retry(Long memberId, Long storeId, Long couponId) {
        storeService.checkOwner(memberId, storeId);
        return tx.execute(s -> {
            Coupon coupon = ownCoupon(storeId, couponId);
            if (coupon.getPosSyncStatus() == CouponPosSyncStatus.UNSUPPORTED) {
                throw new CouponException(HttpStatus.CONFLICT, "COUPON_POS_UNSUPPORTED",
                        "POS 가 지원하지 않는 조건이라 다시 보내도 같아요. 조건을 바꿔 새로 추천받아 주세요");
            }
            approvalService.retryCouponCreate(storeId, couponId);   // FAILED 가 아니면 409
            coupon.markPending();
            return view(coupon);
        });
    }

    private CouponPosSyncResponse view(Coupon coupon) {
        ApprovalExecution e = approvalService.couponCreateOf(coupon.getStoreId(), coupon.getId()).orElse(null);
        boolean manual = e != null && e.status() == ExecutionStatus.CHECKING && e.checkCount() >= MAX_CHECKS;
        return new CouponPosSyncResponse(coupon.getId(), coupon.getName(), coupon.getValidFrom(), coupon.getValidTo(), coupon.getPosSyncStatus(),
                coupon.getPosCouponCode(), coupon.getPosSyncedAt(), e == null ? null : e.status(), e == null ? null : e.errorMsg(),
                e == null ? 0 : e.checkCount(), manual, e == null ? null : e.executedAt(), e == null ? null : e.lastCheckedAt(),
                coupon.getPosSyncStatus() == CouponPosSyncStatus.FAILED);
    }

    private Coupon ownCoupon(Long storeId, Long couponId) {
        return couponRepository.findById(couponId).filter(c -> c.getStoreId().equals(storeId))
                .orElseThrow(() -> new CouponException(HttpStatus.NOT_FOUND, "COUPON_NOT_FOUND", "쿠폰을 찾을 수 없어요"));
    }

    private Coupon coupon(ApprovalExecution task) {
        return couponRepository.findById(task.couponId()).orElseThrow();
    }

}
