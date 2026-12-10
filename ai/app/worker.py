"""워커 실행 명령: 작업 등록부에서 작업을 받아 처리한다 (#36).

    python -m app.worker

- API 서버(app.main)와 같은 이미지 · 다른 프로세스로 띄운다 (ai-api · ai-worker).
- 필요한 환경변수: AI_DATABASE_URL · SPRING_BASE_URL · INTERNAL_API_TOKEN · LLM 키
  LLM 은 AI_PROVIDER 로 고른다: anthropic(기본, ANTHROPIC_API_KEY · AI_MODEL 선택) · openai(OPENAI_API_KEY · OPENAI_MODEL 필수)
  LangSmith 추적을 켜면(LANGSMITH_TRACING=true) LANGSMITH_API_KEY 도 필요하다.
  하나라도 없으면 이름만 알려 주고 바로 끝낸다 (값은 출력하지 않는다).
  실행기 주소(EXECUTOR_BASE_URL)는 주문서 만들기 작업과 발주 제안의 쇼핑몰(BROWSER) 상품 확인(#580)이 쓴다. 없어도 워커는 뜨고,
  주문서 만들기는 FAILED, 발주 제안은 그 조회가 LOOKUP_ERROR 라 작업이 멈춘다.
- 지표: Prometheus 가 읽는 포트 9101 (app/metrics.py, LLM 토큰 · 호출 시간). 밖에 열지 않는다.
- 로그는 표준 출력 JSON 한 줄씩 (app/logs.py). 작업을 처리하는 동안은 jobId · traceId 가 붙는다.
- 표는 만들지 않는다. 배포할 때 python -m app.db.migrate 를 먼저 돌린다.
- 종료 신호(SIGTERM · Ctrl+C)를 받으면 지금 작업을 끝낸 뒤 멈춘다.
"""

import logging
import os
import signal
import socket
import threading
from collections.abc import Callable
from dataclasses import dataclass

import openai
from langchain_anthropic import ChatAnthropic
from langchain_core.language_models import BaseChatModel
from langchain_openai import ChatOpenAI
from langgraph.checkpoint.postgres import PostgresSaver

from app.browser_picker import LlmStepPicker
from app.clients.spring_http import HttpSpringClient
from app.config import AiProvider, Settings, get_settings
from app.db.pool import make_pool
from app.graphs.coupon import LlmConditionWriter
from app.graphs.home_analysis import LlmHomeAnalysisWriter
from app.graphs.menu_improve import LlmImproveWriter
from app.graphs.purchase import LlmCandidatePicker
from app.graphs.recipe import LlmDraftWriter
from app.graphs.sales_analysis import LlmAnalysisWriter
from app.jobs.handlers import (
    CouponSuggestHandler,
    HomeAnalysisHandler,
    MenuImproveSuggestHandler,
    NewMenuSuggestHandler,
    PurchaseExecuteHandler,
    PurchaseSuggestHandler,
    RecipeDraftHandler,
    SalesAnalysisHandler,
    ScopedHandlers,
)
from app.jobs.registry import JobRegistry
from app.jobs.worker import Worker
from app.logs import configure_logging
from app.metrics import WORKER_METRICS_PORT, init_series, start_metrics_server
from app.models.job import JobType
from app.tracing import tracing_from_settings

logger = logging.getLogger(__name__)

IDLE_SECONDS = 1.0                              # 받을 작업이 없을 때 기다리는 시간
ERROR_SECONDS = 5.0                             # DB 연결 실패 등 예상 못 한 오류 뒤 기다리는 시간
MODEL_TIMEOUT_SECONDS = 60.0                    # LLM 요청 한 번의 제한 시간
MODEL_MAX_TOKENS = 16000
# 다시 시도하기 전에 SDK 가 기다리는 시간: 보통 최대 8초 (Anthropic · OpenAI SDK 같음), 서버가 retry-after 를 주면 그만큼
SDK_BACKOFF_MAX_SECONDS = 8.0


@dataclass(frozen=True)
class RetryLimits:
    max_retries: int                            # SDK 가 다시 시도하는 횟수 (시간 초과 · 429 · 5xx · 연결 오류)
    retry_after_max_seconds: float              # SDK 가 따르는 retry-after 의 최댓값


RETRY_LIMITS = {
    # 🚨 가정: retry-after 는 60초를 넘지 않는다 (분 단위 사용 한도). Anthropic SDK 는 이 값에 상한을 두지 않는다
    AiProvider.ANTHROPIC: RetryLimits(max_retries=2, retry_after_max_seconds=60.0),
    # OpenAI SDK 는 retry-after 를 120초까지 따른다 (openai._constants.MAX_RETRY_AFTER_DELAY).
    # 2번 다시 시도하면 최악 300초로 작업 기한을 넘으므로 1번만 다시 시도한다
    AiProvider.OPENAI: RetryLimits(max_retries=1, retry_after_max_seconds=120.0),
}

API_KEY_NAMES = {AiProvider.ANTHROPIC: "ANTHROPIC_API_KEY", AiProvider.OPENAI: "OPENAI_API_KEY"}
MODEL_NAMES = {AiProvider.ANTHROPIC: "AI_MODEL", AiProvider.OPENAI: "OPENAI_MODEL"}
# 회사 SDK 가 따로 던지는 "출력 형식 실패" 오류. 재시도해도 같은 값을 다시 사므로 GENERATION_FAILED 로 끝낸다
FORMAT_ERRORS = {
    AiProvider.ANTHROPIC: (),
    # 출력이 max_tokens 에서 잘림 · 콘텐츠 필터로 멈춤
    AiProvider.OPENAI: (openai.LengthFinishReasonError, openai.ContentFilterFinishReasonError),
}
# 위 오류 중 모델 거절(콘텐츠 필터)인 것. 신메뉴는 사장님 조건 때문일 수 있어 조건을 고치게 안내한다
REFUSAL_ERRORS = {AiProvider.ANTHROPIC: (), AiProvider.OPENAI: (openai.ContentFilterFinishReasonError,)}
# 고정 프롬프트에 cache_control 을 붙일지 (app/browser_picker.py). OpenAI 는 1024 토큰 이상이면 알아서 캐시하고 이 표시를 모른다
PROMPT_CACHE = {AiProvider.ANTHROPIC: True, AiProvider.OPENAI: False}


def model_call_worst_seconds(provider: AiProvider = AiProvider.ANTHROPIC) -> float:
    """LLM 호출 한 번(SDK 재시도 포함)이 가장 오래 걸리는 시간(초). Claude 196초 · OpenAI 180초.

    다시 시도하기 전의 시도 하나는 둘 중 하나다
    - 시간 초과: 제한 시간 + 최대 8초 대기
    - 오류 응답(429 등)이 바로 옴: retry-after 만큼 대기
    작업 기한(app.jobs.worker.LEASE)보다 넉넉히 짧아야 한다 (tests/test_worker_main.py 가 확인).
    """
    limits = RETRY_LIMITS[provider]
    one_retry = max(MODEL_TIMEOUT_SECONDS + SDK_BACKOFF_MAX_SECONDS, limits.retry_after_max_seconds)
    return one_retry * limits.max_retries + MODEL_TIMEOUT_SECONDS


def api_key(settings: Settings) -> str:
    keys = {AiProvider.ANTHROPIC: settings.anthropic_api_key, AiProvider.OPENAI: settings.openai_api_key}
    return keys[settings.ai_provider].get_secret_value()


def missing_settings(settings: Settings) -> list[str]:
    required = {
        "AI_DATABASE_URL": settings.ai_database_url.get_secret_value(),
        "SPRING_BASE_URL": settings.spring_base_url,
        "INTERNAL_API_TOKEN": settings.internal_api_token.get_secret_value(),
        API_KEY_NAMES[settings.ai_provider]: api_key(settings),
        MODEL_NAMES[settings.ai_provider]: settings.model_name(),    # OpenAI 는 기본 모델이 없어 직접 정한다
    }
    if settings.langsmith_tracing:
        required["LANGSMITH_API_KEY"] = settings.langsmith_api_key.get_secret_value()
    return [name for name, value in required.items() if not value]


def build_chat_model(settings: Settings) -> BaseChatModel:
    """고른 회사의 LLM. 만들기만 하고 부르지는 않는다."""
    retries = RETRY_LIMITS[settings.ai_provider].max_retries
    if settings.ai_provider == AiProvider.OPENAI:
        return ChatOpenAI(
            model=settings.model_name(),
            api_key=api_key(settings),
            max_tokens=MODEL_MAX_TOKENS,
            timeout=MODEL_TIMEOUT_SECONDS,
            max_retries=retries,
        )
    return ChatAnthropic(
        model=settings.model_name(),
        api_key=api_key(settings),
        max_tokens=MODEL_MAX_TOKENS,
        default_request_timeout=MODEL_TIMEOUT_SECONDS,
        max_retries=retries,
    )


def build_worker(settings: Settings) -> tuple[Worker, Callable[[], None]]:
    """(워커, 끝낼 때 부를 정리 함수). 연결만 만들고 LLM · Spring 은 아직 부르지 않는다."""
    pool = make_pool(settings.ai_database_url.get_secret_value())
    spring = HttpSpringClient(settings.spring_base_url, settings.internal_api_token.get_secret_value())
    chat_model = build_chat_model(settings)
    format_errors = FORMAT_ERRORS[settings.ai_provider]
    writer = LlmDraftWriter(chat_model, format_errors, REFUSAL_ERRORS[settings.ai_provider])
    handlers = {
        JobType.RECIPE_DRAFT: RecipeDraftHandler(spring, writer),
        JobType.NEW_MENU_SUGGEST: NewMenuSuggestHandler(spring, writer),
        JobType.MENU_IMPROVE_SUGGEST: MenuImproveSuggestHandler(spring, LlmImproveWriter(chat_model, format_errors)),
        JobType.COUPON_SUGGEST: CouponSuggestHandler(spring, LlmConditionWriter(chat_model, format_errors)),
        JobType.PURCHASE_SUGGEST: PurchaseSuggestHandler(
            spring, LlmCandidatePicker(chat_model, format_errors), settings.executor_base_url),
        JobType.PURCHASE_EXECUTE: PurchaseExecuteHandler(
            spring, LlmStepPicker(chat_model, format_errors, PROMPT_CACHE[settings.ai_provider]), settings.executor_base_url),
        # 운영 분석은 작업 종류 하나를 입력의 scope 로 나눈다
        JobType.OPERATIONS_ANALYSIS: ScopedHandlers({
            "SALES": SalesAnalysisHandler(spring, LlmAnalysisWriter(chat_model, format_errors)),
            "HOME": HomeAnalysisHandler(spring, LlmHomeAnalysisWriter(chat_model, format_errors)),
        }),
    }
    owner = f"{socket.gethostname()}-{os.getpid()}"[:64]
    tracing = tracing_from_settings(settings)
    worker = Worker(JobRegistry(pool), handlers, spring, PostgresSaver(pool), owner, tracing)

    def close() -> None:
        tracing.flush()
        spring.close()
        pool.close()

    return worker, close


def run_forever(
    worker: Worker,
    stop: threading.Event,
    idle_seconds: float = IDLE_SECONDS,
    error_seconds: float = ERROR_SECONDS,
) -> None:
    """stop 이 켜질 때까지 작업을 하나씩 처리한다. 오류가 나도 멈추지 않고 잠시 쉬었다가 다시 한다."""
    while not stop.is_set():
        try:
            did_work = worker.run_once()
        except Exception:
            logger.exception("워커 반복 중 오류. %s초 뒤 다시 시도", error_seconds)
            stop.wait(error_seconds)
            continue
        if not did_work:
            stop.wait(idle_seconds)


def main() -> None:
    configure_logging()
    settings = get_settings()
    missing = missing_settings(settings)
    if missing:
        raise SystemExit(f"워커 환경변수가 없습니다: {', '.join(missing)}")

    worker, close = build_worker(settings)
    start_metrics_server(WORKER_METRICS_PORT)
    init_series([job_type.value for job_type in JobType], settings.model_name())   # 첫 호출이 합계에서 빠지지 않게
    stop = threading.Event()
    for sig in (signal.SIGTERM, signal.SIGINT):
        signal.signal(sig, lambda *_: stop.set())

    logger.info(
        "워커 시작 (%s 모델 %s, 추적 %s)",
        settings.ai_provider,
        settings.model_name(),
        "켜짐" if settings.langsmith_tracing else "꺼짐",
    )
    try:
        run_forever(worker, stop)
    finally:
        close()
        logger.info("워커 종료")


if __name__ == "__main__":
    main()
