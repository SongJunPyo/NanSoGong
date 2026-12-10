"""📊 AI 워커 지표 (Prometheus): LLM 토큰 수 · 호출 수 · 응답 시간.

자세한 추적(프롬프트 · 단계)은 LangSmith 가 맡고, 여기서는 Grafana 에 그릴 숫자만 남긴다.
- 워커는 웹 서버가 아니라 지표 전용 포트(WORKER_METRICS_PORT)를 따로 연다. Prometheus 만 읽는다 (인터넷에 열지 않는다)
- 라벨은 작업 종류 · 모델 이름만 둔다. 매장 · 작업 ID 는 넣지 않는다 (작업마다 시계열이 늘어난다).
  작업 하나를 보려면 운영 현황 표의 LangSmith 링크를 쓴다
- 프롬프트 · 응답 문장은 남기지 않는다 (docs/rules/ai.md 프롬프트 · 추적 · 비용)
- 그래프 실행 config 의 callbacks 로 붙인다 (app/jobs/worker.py). LangSmith 추적을 꺼도 지표는 남는다
- LangChain 을 거치지 않는 호출(Anthropic SDK 를 바로 부르는 트렌드 검색, ai-api)은 세지 않는다
"""

import logging
import time
from collections.abc import Iterable
from typing import Any
from uuid import UUID

from langchain_core.callbacks import BaseCallbackHandler
from langchain_core.outputs import LLMResult
from prometheus_client import Counter, Histogram, start_http_server

logger = logging.getLogger(__name__)

WORKER_METRICS_PORT = 9101                      # node_exporter(9100) 다음 번호. dev compose · prod 보안 그룹과 같은 값
UNKNOWN_MODEL = "unknown"

TOKEN_KINDS = ("input", "output", "cache_read", "cache_creation")
CACHE_CREATION_TTL_KEYS = ("ephemeral_5m_input_tokens", "ephemeral_1h_input_tokens")
LLM_TOKENS = Counter(
    "nansogong_llm_tokens",
    "LLM 토큰 수 (kind: input · output · cache_read · cache_creation). input 은 캐시 몫을 포함한 전체 입력이다",
    ["job_type", "model", "kind"],
)
LLM_CALLS = Counter(
    "nansogong_llm_calls",
    "LLM 호출 수 (result: ok · error). SDK 안의 재시도는 한 번으로 센다",
    ["job_type", "model", "result"],
)
LLM_SECONDS = Histogram(
    "nansogong_llm_call_duration_seconds",
    "LLM 호출 한 번의 응답 시간(초). SDK 재시도 시간을 포함한다 (최악 196초, app/worker.py model_call_worst_seconds)",
    ["job_type", "model"],
    buckets=(1, 2, 5, 10, 20, 30, 60, 120, 200),
)


def start_metrics_server(port: int = WORKER_METRICS_PORT) -> None:
    """지표 포트를 연다. 열지 못해도(포트 사용 중) 워커는 계속 돈다 (지표만 빠진다)."""
    try:
        start_http_server(port)
    except OSError:
        logger.warning("지표 포트 %s 를 열지 못함. 워커는 계속 돌고 Prometheus 지표만 빠진다", port)


def init_series(job_types: Iterable[str], model: str) -> None:
    """작업 종류 × 모델 칸을 0 으로 미리 만든다 (워커 시작 시).

    지표 칸은 처음 값이 올라갈 때 생기는데, Prometheus 는 처음 본 값(1)을 증가로 세지 못한다.
    → 첫 배포 · 처음 쓰는 작업 종류 · prod 새 서버의 첫 호출이 increase() 합계에서 빠진다
    model 은 settings.model_name() (LangChain 이 호출 metadata 에 넣는 ls_model_name 과 같은 값)
    """
    for job_type in job_types:
        for result in ("ok", "error"):
            LLM_CALLS.labels(job_type, model, result)
        for kind in TOKEN_KINDS:
            LLM_TOKENS.labels(job_type, model, kind)
        LLM_SECONDS.labels(job_type, model)


def _model_from_metadata(metadata: dict[str, Any] | None) -> str | None:
    # LangChain 채팅 모델은 호출 metadata 에 ls_model_name 을 넣는다
    name = (metadata or {}).get("ls_model_name")
    return str(name) if name else None


def _model_from_response(response: LLMResult) -> str | None:
    name = (response.llm_output or {}).get("model_name") or (response.llm_output or {}).get("model")
    if name:
        return str(name)
    for generations in response.generations:
        for generation in generations:
            meta = getattr(getattr(generation, "message", None), "response_metadata", None) or {}
            if meta.get("model_name") or meta.get("model"):
                return str(meta.get("model_name") or meta.get("model"))
    return None


def token_counts(response: LLMResult) -> dict[str, int]:
    """응답 안의 토큰 수 (TOKEN_KINDS). 모델이 사용량을 주지 않으면 빈 dict.

    LangChain 은 input_tokens 에 캐시에서 읽은 · 캐시에 쓴 토큰까지 더해 준다 (langchain-anthropic _create_usage_metadata).
    → input 은 캐싱 전후에 같은 기준으로 비교할 수 있고, 그중 캐시 몫은 input_token_details 의 cache_read · cache_creation 이다
    """
    counts = dict.fromkeys(TOKEN_KINDS, 0)
    found = False
    for generations in response.generations:
        for generation in generations:
            usage = getattr(getattr(generation, "message", None), "usage_metadata", None)
            if not usage:
                continue
            found = True
            details = usage.get("input_token_details") or {}
            counts["input"] += int(usage.get("input_tokens") or 0)
            counts["output"] += int(usage.get("output_tokens") or 0)
            counts["cache_read"] += int(details.get("cache_read") or 0)
            counts["cache_creation"] += cache_creation_tokens(details)
    return counts if found else {}


def cache_creation_tokens(details: dict[str, Any]) -> int:
    """캐시에 쓴 토큰. TTL 별 칸(5분 · 1시간)이 오면 LangChain 은 그쪽에 넣고 cache_creation 을 0 으로 둔다 (두 번 세지 않게)."""
    by_ttl = sum(int(details.get(key) or 0) for key in CACHE_CREATION_TTL_KEYS)
    return by_ttl or int(details.get("cache_creation") or 0)


class LlmMetrics(BaseCallbackHandler):
    """작업 하나의 그래프 실행에 붙이는 콜백. 그 안의 LLM 호출을 job_type 라벨로 센다.

    콜백 안에서 오류가 나도 작업은 멈추지 않는다 (raise_error 기본값 False → LangChain 이 경고만 남긴다).
    """

    def __init__(self, job_type: str):
        self._job_type = job_type
        self._started: dict[UUID, tuple[float, str | None]] = {}

    def on_chat_model_start(
        self, serialized: dict[str, Any], messages: list, *, run_id: UUID,
        metadata: dict[str, Any] | None = None, **kwargs: Any,
    ) -> None:
        self._started[run_id] = (time.monotonic(), _model_from_metadata(metadata))

    def on_llm_start(
        self, serialized: dict[str, Any], prompts: list[str], *, run_id: UUID,
        metadata: dict[str, Any] | None = None, **kwargs: Any,
    ) -> None:
        self._started[run_id] = (time.monotonic(), _model_from_metadata(metadata))

    def on_llm_end(self, response: LLMResult, *, run_id: UUID, **kwargs: Any) -> None:
        started, model = self._started.pop(run_id, (None, None))
        model = model or _model_from_response(response) or UNKNOWN_MODEL
        if started is not None:
            LLM_SECONDS.labels(self._job_type, model).observe(time.monotonic() - started)
        for kind, count in token_counts(response).items():
            LLM_TOKENS.labels(self._job_type, model, kind).inc(count)
        LLM_CALLS.labels(self._job_type, model, "ok").inc()

    def on_llm_error(self, error: BaseException, *, run_id: UUID, **kwargs: Any) -> None:
        started, model = self._started.pop(run_id, (None, None))
        model = model or UNKNOWN_MODEL
        if started is not None:
            LLM_SECONDS.labels(self._job_type, model).observe(time.monotonic() - started)
        LLM_CALLS.labels(self._job_type, model, "error").inc()
