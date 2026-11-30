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
import java.util.Map;

/**
 * AI 작업 시작 (#82): ai_job 행을 만들고 Python 에 접수를 보낸다. 레시피 초안 · 쿠폰 · 발주 제안이 같이 쓴다.
 * 규칙: docs/rules/db.md "AI 작업 기록 (ai_job)".
 * <ul>
 *   <li>같은 매장 · 작업 종류 · 업무 키로 진행 중인 작업이 있으면 새로 만들지 않고 그 작업을 돌려준다 (버튼을 두 번 눌러도 하나)</li>
 *   <li>행 저장은 짧은 트랜잭션으로 먼저 커밋하고, Python 호출은 트랜잭션 밖에서 한다 (호출이 느려도 DB 연결을 잡지 않는다)</li>
 *   <li>접수가 안 되면 작업을 FAILED(error_code)로 닫고 503</li>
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
     * @param requestParams ai_job.request_params 에 남길 요청 내용 (화면에 주지 않는다)
     * @param input         Python 에 넘길 작업 입력 (작업 종류마다 모양이 정해져 있다)
     */
    public Started start(Long storeId, Long memberId, AgentJobType jobType, String workflowKey,
                         Map<String, Object> requestParams, Map<String, Object> input) {
        if (jobType == AgentJobType.PURCHASE_EXECUTE) {
            throw new IllegalArgumentException("발주 실행은 매장당 하나라 이 메서드로 시작하지 않는다");
        }
        Started started;
        try {
            started = tx.execute(s -> createOrGetActive(storeId, memberId, jobType, workflowKey, requestParams));
        } catch (DataIntegrityViolationException e) {
            // 같은 업무를 동시에 시작해 유일 인덱스(uq_ai_job_active_workflow)에 막힘 → 먼저 만든 작업을 돌려준다
            started = tx.execute(s -> agentJobRepository.findActiveForUpdate(storeId, jobType, workflowKey)
                    .map(job -> new Started(AgentJobResponse.from(job), false))
                    .orElseThrow(() -> e));
        }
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
        tx.executeWithoutResult(s -> agentJobRepository.findByIdForUpdate(jobId)
                .filter(j -> j.getStatus() == AgentJobStatus.PENDING && j.getLastReportSeq() == 0)   // 그사이 보고가 왔으면 두지 않는다
                .ifPresent(j -> j.failByServer(errorCode, Instant.now())));
        throw new ResponseStatusException(HttpStatus.SERVICE_UNAVAILABLE, AgentAiClient.NOT_CONFIGURED.equals(errorCode)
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
