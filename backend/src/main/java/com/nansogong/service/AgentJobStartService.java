package com.nansogong.service;

import com.nansogong.dto.AgentJobResponse;
import com.nansogong.model.AgentJob;
import com.nansogong.model.AgentJobStatus;
import com.nansogong.model.AgentJobType;
import com.nansogong.repository.AgentJobRepository;
import lombok.extern.slf4j.Slf4j;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.server.ResponseStatusException;

import java.time.Instant;
import java.util.EnumSet;
import java.util.Map;
import java.util.Optional;
import java.util.Set;

/**
 * AI 작업 시작 (#82): ai_job 행을 만들고 Python 에 접수를 보낸다. 레시피 초안 · 쿠폰 · 발주 제안이 같이 쓴다.
 * 규칙: docs/rules/db.md "AI 작업 기록 (ai_job)".
 * <ul>
 *   <li>같은 매장 · 작업 종류 · 업무 키로 진행 중인 작업이 있으면 새로 만들지 않고 그 작업을 돌려준다 (버튼을 두 번 눌러도 하나)</li>
 *   <li>행 저장은 짧은 트랜잭션으로 먼저 커밋하고, Python 호출은 트랜잭션 밖에서 한다 (호출이 느려도 DB 연결을 잡지 않는다)</li>
 *   <li>접수가 안 되면 작업을 FAILED(error_code)로 닫는다. 다시 하면 될 수 있으면(연결 실패 · 시간 초과 · 5xx · 미설정) 503,
 *       Python 이 거절했으면(400 · 401 · 409: 우리 요청 · 설정 잘못이라 다시 눌러도 같다) 500. 화면 문구는 같다</li>
 *   <li>시간 초과였는데 그사이 Python 보고가 왔으면(실제로는 접수됨) 닫지 않고 그 작업을 그대로 돌려준다 (PR #112 리뷰)</li>
 * </ul>
 * 매장 권한 · 대상(메뉴 등) 확인은 부르는 쪽이 한다.
 */
@Slf4j
@Service
public class AgentJobStartService {

    /** 재시도 가능한 실패(연결 실패 · 시간 초과 · 5xx)일 때 같은 jobId 로 한 번 더 보낸다 */
    static final int SUBMIT_ATTEMPTS = 2;

    private final AgentJobRepository agentJobRepository;
    private final AgentAiClient agentAiClient;
    private final TransactionTemplate tx;

    public AgentJobStartService(AgentJobRepository agentJobRepository, AgentAiClient agentAiClient,
                                PlatformTransactionManager transactionManager) {
        this.agentJobRepository = agentJobRepository;
        this.agentAiClient = agentAiClient;
        this.tx = new TransactionTemplate(transactionManager);
        this.tx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
    }

    /** 시작 결과. created 가 false 면 이미 진행 중이던 작업이다 */
    public record Started(AgentJobResponse job, boolean created) {}

    /**
     * 같은 매장 · 작업 종류 · 업무 키로 진행 중인 작업 (없으면 빈 값). 시작 전 조건 검사보다 먼저 볼 때 쓴다
     * (#188 리뷰: 메뉴 개선 추천이 도는 사이 후보에서 빠져도 다시 누르면 그 작업을 돌려준다). 발주 실행은 받지 않는다.
     */
    public Optional<AgentJobResponse> findActive(Long storeId, AgentJobType jobType, String workflowKey) {
        if (jobType == AgentJobType.PURCHASE_EXECUTE) {
            throw new IllegalArgumentException("발주 실행은 매장당 하나라 이 메서드로 찾지 않는다");
        }
        return tx.execute(s -> agentJobRepository.findActiveForUpdate(storeId, jobType, workflowKey).map(AgentJobResponse::from));
    }

    /** 진행 중 상태 (PENDING · RUNNING · WAITING_AUTH) */
    private static final Set<AgentJobStatus> ACTIVE = EnumSet.of(AgentJobStatus.PENDING, AgentJobStatus.RUNNING, AgentJobStatus.WAITING_AUTH);

    /**
     * 화면 조회용 진행 중 작업 (#573 · #574 리뷰, 없으면 빈 값). findActive 와 달리 행을 잠그지 않는다 (워커 보고 · 정리 작업과 부딪히지 않게).
     * 기한이 지났는데 정리 전이면 FAILED · TIMED_OUT 으로 보여 준다 (매출 분석 runningJob 과 같음). 발주 실행은 받지 않는다.
     */
    public Optional<AgentJobResponse> findRunning(Long storeId, AgentJobType jobType, String workflowKey) {
        if (jobType == AgentJobType.PURCHASE_EXECUTE) {
            throw new IllegalArgumentException("발주 실행은 매장당 하나라 이 메서드로 찾지 않는다");
        }
        return agentJobRepository.findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(storeId, jobType, workflowKey, ACTIVE)
                .map(job -> AgentJobResponse.from(job, Instant.now()));
    }

    /**
     * @param requestParams ai_job.request_params 에 남길 요청 내용 (화면에 주지 않는다)
     * @param input         Python 에 넘길 작업 입력 (작업 종류마다 모양이 정해져 있다)
     */
    public Started start(Long storeId, Long memberId, AgentJobType jobType, String workflowKey,
                         Map<String, Object> requestParams, Map<String, Object> input) {
        return submit(create(storeId, memberId, jobType, workflowKey, requestParams, false), input);
    }

    /**
     * 같은 매장 · 작업 종류 · 업무 키의 작업이 상태와 상관없이 하나도 없을 때만 시작한다 (#165 홈 분석: 하루 한 번 자동 시작).
     * 이미 있으면 빈 값. 확인과 행 저장을 업무 키 잠금(AgentJobRepository.lockWorkflow)을 잡은 한 트랜잭션에서 한다:
     * 동시에 와도 하나만 만들고, 먼저 만든 작업이 접수에 실패해 닫힌 뒤에 온 요청도 새로 만들지 않는다 (PR #308 리뷰).
     * 접수 실패는 start 와 같다 (작업을 FAILED 로 닫고 503 · 500).
     */
    public Optional<Started> startIfNone(Long storeId, Long memberId, AgentJobType jobType, String workflowKey,
                                         Map<String, Object> requestParams, Map<String, Object> input) {
        return Optional.ofNullable(create(storeId, memberId, jobType, workflowKey, requestParams, true))
                .map(started -> submit(started, input));
    }

    /**
     * 쇼핑몰 주문서 AI 작업 (#408, contracts/purchase-execute): 실행기가 CREATE_CHECKOUT 을 받으면(202) 시작한다.
     * 작업 입력 · request_params = { commandId }, execution_id = 주문서 실행, 업무 키 purchase-checkout:{commandId}.
     * 매장에 진행 중인 주문서 작업이 있으면(유일 인덱스 uq_ai_job_active_execute) 409 — 실행기는 한 번에 명령 하나라 부르는 쪽이 나중에 다시 시작한다.
     * Python 접수 실패는 start 와 같다 (작업을 FAILED 로 닫고 503 · 500).
     */
    public AgentJobResponse startPurchaseExecute(Long storeId, Long memberId, Long executionId, java.util.UUID commandId) {
        Map<String, Object> params = Map.of("commandId", commandId.toString());
        Started created;
        try {
            created = tx.execute(s -> {
                AgentJob job = AgentJob.create(storeId, memberId, AgentJobType.PURCHASE_EXECUTE, "purchase-checkout:" + commandId, params,
                        Instant.now().plus(AgentJobService.timeoutOf(AgentJobType.PURCHASE_EXECUTE)));
                job.linkExecution(executionId);
                return new Started(AgentJobResponse.from(agentJobRepository.saveAndFlush(job)), true);
            });
        } catch (DataIntegrityViolationException e) {
            throw new ResponseStatusException(HttpStatus.CONFLICT, "이 매장의 주문서 작업이 아직 진행 중이에요");
        }
        return submit(created, params).job();
    }

    /** 성공·진행 작업을 재사용하고, 실패 후 30분·총 3회 상한을 잠금 안에서 확인한다 (#304). */
    public Optional<Started> startWeekly(Long storeId, Long memberId, String workflowKey,
                                         Map<String, Object> params, Instant now) {
        Started created = tx.execute(s -> {
            AgentJobType type = AgentJobType.OPERATIONS_ANALYSIS;
            agentJobRepository.lockWorkflow(storeId, type.name(), workflowKey);
            if (agentJobRepository.findFirstByStoreIdAndJobTypeAndWorkflowKeyAndStatusInOrderByIdDesc(
                    storeId, type, workflowKey, java.util.Set.of(AgentJobStatus.SUCCEEDED)).isPresent()) return null;
            // 완료 보고와 만료 정리가 경합해도 성공 결과를 실패로 덮지 않게 활성 행부터 잠근다.
            var active = agentJobRepository.findActiveForUpdate(storeId, type, workflowKey);
            if (active.isPresent()) {
                AgentJob job = active.get();
                if (job.getExpiresAt().isAfter(now)) return null;
                job.failByServer("TIMED_OUT", now);
                agentJobRepository.flush();
            }
            var latest = agentJobRepository.findFirstByStoreIdAndJobTypeAndWorkflowKeyOrderByIdDesc(storeId, type, workflowKey);
            if (latest.isPresent()) {
                AgentJob job = latest.get();
                if (job.getStatus() == AgentJobStatus.SUCCEEDED) return null;
                Instant ended = job.getFinishedAt() == null ? job.getCreatedAt() : job.getFinishedAt();
                if (now.isBefore(ended.plus(java.time.Duration.ofMinutes(30)))) return null;
            }
            if (agentJobRepository.countByStoreIdAndJobTypeAndWorkflowKey(storeId, type, workflowKey) >= 3) return null;
            return createOrGetActive(storeId, memberId, type, workflowKey, params);
        });
        return Optional.ofNullable(created).map(started -> submit(started, params));
    }

    /** 행을 만든다 (진행 중이 있으면 그 작업). onlyIfNone 이면 잠근 뒤 작업이 하나라도 있으면 null */
    private Started create(Long storeId, Long memberId, AgentJobType jobType, String workflowKey,
                           Map<String, Object> requestParams, boolean onlyIfNone) {
        if (jobType == AgentJobType.PURCHASE_EXECUTE) {
            throw new IllegalArgumentException("발주 실행은 매장당 하나라 이 메서드로 시작하지 않는다");
        }
        try {
            return tx.execute(s -> {
                agentJobRepository.lockWorkflow(storeId, jobType.name(), workflowKey);
                if (onlyIfNone) {
                    if (agentJobRepository.existsByStoreIdAndJobTypeAndWorkflowKey(storeId, jobType, workflowKey)) {
                        return null;
                    }
                }
                return createOrGetActive(storeId, memberId, jobType, workflowKey, requestParams);
            });
        } catch (DataIntegrityViolationException e) {
            // 같은 업무를 동시에 시작해 유일 인덱스(uq_ai_job_active_workflow)에 막힘 → 먼저 만든 작업을 돌려준다
            return tx.execute(s -> agentJobRepository.findActiveForUpdate(storeId, jobType, workflowKey)
                    .map(job -> new Started(AgentJobResponse.from(job), false))
                    .orElseThrow(() -> e));
        }
    }

    /** 새로 만든 작업을 Python 에 접수한다. 새로 만들지 않았으면 그대로 돌려준다 */
    private Started submit(Started started, Map<String, Object> input) {
        if (!started.created()) {
            return started;
        }

        Long jobId = started.job().jobId();
        AgentJob job = agentJobRepository.findById(jobId).orElseThrow();
        AgentAiClient.Submit result = null;
        for (int i = 0; i < SUBMIT_ATTEMPTS; i++) {
            result = agentAiClient.submit(job, input);
            if (result.accepted() || !result.retryable()) {
                break;
            }
        }
        if (result.accepted()) {
            return started;
        }
        String errorCode = result.errorCode();
        AgentJobResponse reported = tx.execute(s -> {
            AgentJob j = agentJobRepository.findByIdForUpdate(jobId).orElseThrow();
            if (j.getStatus() == AgentJobStatus.PENDING && j.getLastReportSeq() == 0) {
                j.failByServer(errorCode, Instant.now());
                return null;
            }
            return AgentJobResponse.from(j);   // 그사이 보고가 옴: Python 이 실제로는 접수했다
        });
        if (reported != null) {
            log.info("AI 접수 응답은 실패({})였지만 보고가 와서 진행 중으로 둠: jobId={}", errorCode, jobId);
            return new Started(reported, true);
        }
        boolean retryable = result.retryable() || AgentAiClient.NOT_CONFIGURED.equals(errorCode);
        throw new ResponseStatusException(retryable ? HttpStatus.SERVICE_UNAVAILABLE : HttpStatus.INTERNAL_SERVER_ERROR,
                AgentAiClient.NOT_CONFIGURED.equals(errorCode)
                        ? "AI 서비스가 설정되지 않았어요" : "AI 서비스에 연결하지 못했어요. 잠시 후 다시 시도해 주세요");
    }

    private Started createOrGetActive(Long storeId, Long memberId, AgentJobType jobType, String workflowKey,
                                      Map<String, Object> requestParams) {
        Instant now = Instant.now();
        var active = agentJobRepository.findActiveForUpdate(storeId, jobType, workflowKey);
        if (active.isPresent()) {
            AgentJob job = active.get();
            if (job.getExpiresAt().isAfter(now)) {
                return new Started(AgentJobResponse.from(job), false);
            }
            // 기한이 지났는데 정리되지 않은 작업 (만료 정리 작업이 아직 없음). 그대로 두면 이 업무를 다시 시작할 수 없다
            job.failByServer("TIMED_OUT", now);
            agentJobRepository.flush();
            log.info("기한이 지난 AI 작업을 실패로 닫고 새로 시작: jobId={}", job.getId());
        }
        AgentJob job = agentJobRepository.saveAndFlush(AgentJob.create(storeId, memberId, jobType, workflowKey, requestParams,
                now.plus(AgentJobService.timeoutOf(jobType))));
        return new Started(AgentJobResponse.from(job), true);
    }
}
