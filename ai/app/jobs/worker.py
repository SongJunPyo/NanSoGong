"""워커: 등록부에서 작업을 하나씩 받아 그래프를 돌리고, 결과를 Spring 에 보고한다.

한 번 돌 때(run_once) 하는 일
1. 더 시도할 수 없는 작업 정리 (시도 한도 초과 → 실패, 취소 요청 → 취소)
2. 못 보낸 보고 보내기
3. 작업 하나 선점 → 그래프 실행 (단계마다 체크포인트 저장 · 기한 연장 · 취소 확인 · 진행 보고) → 끝내기

재시작 · 재시도: 작업별 체크포인트에서 마지막으로 끝낸 단계 다음부터 이어 간다.
기본 thread_id는 jobId이며 단계별 매출 진단은 이전 워커와 공간을 분리한다.
끝난 단계(LLM 호출 · 제안 저장)를 다시 하지 않는다.
시도 한도 · 기한 · 재시도 간격은 코드가 정한다 (docs/rules/ai.md 한도를 둔다).
"""

import logging
from datetime import timedelta

from langgraph.checkpoint.base import BaseCheckpointSaver

from app.clients.spring import SpringClient, SpringRejected
from app.jobs.handlers import JobHandler, JobStart, ScopedHandlers, select_handler
from app.jobs.registry import JobRecord, JobRegistry, LeaseLost
from app.logs import log_context
from app.metrics import LlmMetrics
from app.models.job import JobErrorCode, JobStatus, JobType
from app.tracing import TRACE_ID_KEY, TraceRun, Tracing

logger = logging.getLogger(__name__)

MAX_ATTEMPTS = 3                                # 오류 · 워커 중단을 포함해 작업 하나를 받는 최대 횟수
# 작업 기한. 단계가 끝날 때마다 이만큼 다시 늘린다 (단계 도중에는 늘리지 않는다)
# → 단계 하나(LLM 호출은 최대 1번)의 최악 시간보다 길어야 한다. 짧으면 단계가 끝날 때 기한이 이미 지나 있어
#   다시 선점되며 시도 횟수를 쓰고, 워커가 여럿이면 다른 워커가 같은 단계를 또 한다
#   Claude 호출 최악 시간은 app/worker.py model_call_worst_seconds (테스트로 확인)
#   Spring ai_job 기한(레시피 초안 5분, 보고가 오면 연장)도 같은 조건이다
LEASE = timedelta(minutes=5)
RETRY_DELAY = timedelta(seconds=10)             # 오류 뒤 다시 받기까지 기다리는 시간 × 시도 횟수


def checkpoint_thread_id(job: JobRecord) -> str:
    """단계별 맥락은 이전 워커의 jobId 체크포인트에서 재개할 수 없게 분리한다."""
    if (job.job_type == JobType.OPERATIONS_ANALYSIS and job.input.get("scope") == "SALES"
            and job.input.get("stage") in ("DIAGNOSIS", "ACTIONS")):
        return f"sales-staged/1:{job.job_id}"
    return str(job.job_id)


def step_name(node: str) -> str:
    """그래프 노드 이름 → 보고 단계 이름 (Spring ai_job.current_step). 예: validate → VALIDATE"""
    return node.upper()


class _Canceled(Exception):
    pass


class Worker:
    def __init__(
        self,
        registry: JobRegistry,
        handlers: dict[JobType, JobHandler | ScopedHandlers],
        spring: SpringClient,
        checkpointer: BaseCheckpointSaver,
        owner: str,
        tracing: Tracing | None = None,
    ):
        self._registry = registry
        self._handlers = handlers
        self._spring = spring
        self._checkpointer = checkpointer
        self._owner = owner
        self._tracing = tracing or Tracing()            # 없으면 추적하지 않는다

    def run_once(self) -> bool:
        """작업을 하나 처리했으면 True, 받을 작업이 없었으면 False."""
        for job_id in self._registry.close_abandoned(MAX_ATTEMPTS):
            logger.warning("작업 %s: 더 시도할 수 없어 끝냄", job_id)
        self.deliver_reports()

        job = self._registry.claim(self._owner, LEASE, MAX_ATTEMPTS)
        if job is None:
            return False
        try:
            self._run(job)
        except LeaseLost:
            logger.warning("작업 %s: 기한이 지나 다른 워커에게 넘어감. 이 워커는 손을 뗀다", job.job_id)
        self.deliver_reports()
        return True

    def deliver_reports(self) -> None:
        """못 보낸 보고를 작업마다 seq 순서대로 보낸다. 한 작업에서 전송 오류가 나면 그 작업의 뒤 보고는 다음 차례로 미룬다."""
        blocked: set[int] = set()
        for pending in self._registry.unsent_reports():
            if pending.job_id in blocked:
                continue
            with log_context(job_id=pending.job_id, trace_id=pending.report.langsmith_trace_id):
                try:
                    self._spring.report(pending.job_id, pending.report)
                except SpringRejected:
                    # 끝난 작업 · 순서 역전 등: 다시 보내도 같은 답이라 보낸 것으로 친다
                    logger.warning("작업 %s 보고 %s: Spring 이 거절", pending.job_id, pending.report.seq)
                except Exception:
                    logger.warning("작업 %s 보고 %s: 전송 실패, 다음에 다시 보냄", pending.job_id, pending.report.seq)
                    blocked.add(pending.job_id)
                    continue
            self._registry.mark_sent(pending.job_id, pending.report.seq)

    # ---------- 작업 하나 ----------

    def _run(self, job: JobRecord) -> None:
        # 접수 API 가 지원하는 종류만 받는다. 종류 하나가 scope 로 업무를 나누면 (운영 분석) 입력의 scope 로 고른다
        handler = select_handler(self._handlers[job.job_type], job.input)
        # 이번 실행 = LangSmith 루트 실행 하나. 재시도 · 재시작하면 새 루트 실행이 생긴다
        trace = self._tracing.start(
            name=job.job_type.value,
            tags=[handler.trace_tag],
            metadata={
                "jobId": job.job_id,
                "jobType": job.job_type.value,
                "workflowKey": job.workflow_key,
                "graphVersion": handler.graph_version,
                "attempt": job.attempts,
            },
        )
        with log_context(job_id=job.job_id, trace_id=trace.trace_id):
            self._run_traced(job, handler, trace)

    def _run_traced(self, job: JobRecord, handler: JobHandler, trace: TraceRun) -> None:
        trace_id = trace.trace_id
        config = {
            **trace.config,
            # 📊 LLM 토큰 · 호출 시간 지표 (app/metrics.py). LangSmith 추적기와 나란히 붙고, 추적을 꺼도 남는다
            "callbacks": [*trace.config.get("callbacks", []), LlmMetrics(job.job_type.value)],
            "configurable": {"thread_id": checkpoint_thread_id(job), TRACE_ID_KEY: trace_id},
        }
        step = step_name(handler.entry_node)

        try:
            graph = handler.build_graph(self._checkpointer)
            # 체크포인트에 남은 다음 단계가 있으면 거기서 이어 간다 (워커 재시작 · 재시도)
            # 그래프가 이미 끝까지 간 작업이면 그래프가 처음 갈림길에서 바로 끝낸다 (LLM · 저장을 다시 하지 않음)
            resume_from = graph.get_state(config).next
            inputs = None if resume_from else handler.initial_state(JobStart(job.job_id, job.workflow_key, job.input))
            if resume_from:
                step = step_name(resume_from[0])
            self._registry.report(job.job_id, self._owner, step, trace_id)
            self.deliver_reports()
            # 노드 하나가 기본 기한보다 오래 걸리는 작업(주문서 만들기)은 시작할 때 기한을 늘린다 (JobHandler lease)
            lease = getattr(handler, "lease", LEASE)
            if lease != LEASE and self._registry.heartbeat(job.job_id, self._owner, lease):
                raise _Canceled

            # durability="sync": 단계마다 체크포인트를 다 쓴 뒤에 다음 단계로 간다 (중간에 죽어도 끝낸 단계는 남는다)
            for update in graph.stream(inputs, config, stream_mode="updates", durability="sync"):
                if self._registry.heartbeat(job.job_id, self._owner, lease):
                    raise _Canceled
                next_nodes = graph.get_state(config).next
                if next_nodes:
                    step = step_name(next_nodes[0])
                    self._registry.report(job.job_id, self._owner, step, trace_id)
                    self.deliver_reports()
                else:
                    step = step_name(next(iter(update)))   # 마지막으로 끝낸 단계

            result = handler.result(graph.get_state(config).values)
        except _Canceled:
            self._registry.finish(job.job_id, self._owner, JobStatus.CANCELED, step)
            logger.info("작업 %s: 취소 요청으로 멈춤", job.job_id)
            return
        except LeaseLost:
            raise
        except SpringRejected:
            # 끝난 작업 · 잘못된 요청: 다시 해도 같은 답이라 재시도(LLM 재호출)하지 않고 끝낸다
            logger.warning("작업 %s: %s 단계에서 Spring 이 거절해 실패로 끝냄", job.job_id, step, exc_info=True)
            self._registry.finish(
                job.job_id, self._owner, JobStatus.FAILED, step, JobErrorCode.SPRING_REJECTED.value, trace_id=trace_id
            )
            return
        except Exception:
            self._fail_or_retry(job, step, trace_id)
            return

        self._registry.finish(
            job.job_id, self._owner, result.status, step, result.error_code, result.suggestion_id, trace_id
        )
        logger.info("작업 %s: %s", job.job_id, result.status)

    def _fail_or_retry(self, job: JobRecord, step: str, trace_id: str | None) -> None:
        if job.attempts >= MAX_ATTEMPTS:
            logger.exception("작업 %s: %s 단계 오류, 시도 한도를 다 써서 실패로 끝냄", job.job_id, step)
            self._registry.finish(
                job.job_id, self._owner, JobStatus.FAILED, step, JobErrorCode.RETRY_EXHAUSTED.value, trace_id=trace_id
            )
        else:
            logger.exception("작업 %s: %s 단계 오류, 나중에 다시 시도 (%s/%s)", job.job_id, step, job.attempts, MAX_ATTEMPTS)
            self._registry.retry_later(job.job_id, self._owner, RETRY_DELAY * job.attempts)
