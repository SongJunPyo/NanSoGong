"""워커 실행 명령 (python -m app.worker): 설정 확인 · 반복 · 조립. 실제 Claude · Spring 호출 없음."""

import threading

import pytest
from langchain_anthropic import ChatAnthropic
from langchain_openai import ChatOpenAI
from pydantic import SecretStr

from app.config import AiProvider, Settings
from app.jobs.handlers import JOB_INPUTS
from app.jobs.worker import LEASE, Worker
from app.worker import build_chat_model, build_worker, missing_settings, model_call_worst_seconds, run_forever

STEP_MARGIN_SECONDS = 60                        # 단계 앞뒤의 진행 보고 · 체크포인트 저장에 쓸 여유


@pytest.mark.parametrize("provider, worst", [(AiProvider.ANTHROPIC, 196), (AiProvider.OPENAI, 180)])
def test_llm_call_ends_well_before_job_lease(provider, worst):
    """LLM 호출이 끝나기 전에 작업 기한이 지나면 다시 선점하며 시도 횟수를 쓴다 (워커가 여럿이면 같은 호출을 또 한다)."""
    assert model_call_worst_seconds(provider) == worst
    assert model_call_worst_seconds(provider) <= LEASE.total_seconds() - STEP_MARGIN_SECONDS


def test_missing_settings_are_listed_by_name():
    settings = Settings(spring_base_url="http://app:8080", anthropic_api_key=SecretStr("sk-test"))

    assert missing_settings(settings) == ["AI_DATABASE_URL", "INTERNAL_API_TOKEN"]


def test_openai_needs_its_own_key_and_model_name():
    # Claude 키 · AI_MODEL 이 있어도 OpenAI 를 고르면 OPENAI_API_KEY · OPENAI_MODEL 이 필요하다 (기본 모델 없음)
    settings = Settings(
        ai_provider="openai",
        ai_database_url=SecretStr("postgresql://x"),
        spring_base_url="http://app:8080",
        internal_api_token=SecretStr("s3cret"),
        anthropic_api_key=SecretStr("sk-ant-test"),
        ai_model="claude-haiku-5-5",
    )

    assert missing_settings(settings) == ["OPENAI_API_KEY", "OPENAI_MODEL"]


def test_model_name_comes_from_the_provider_variable():
    # AI_MODEL 은 Spring 도 Claude 모델로 읽으므로 Claude 에만 쓰고, OpenAI 는 OPENAI_MODEL 을 쓴다
    assert Settings().model_name() == "claude-haiku-5-5"
    assert Settings(ai_model="claude-other", openai_model="gpt-x").model_name() == "claude-other"
    assert Settings(ai_provider="openai", ai_model="claude-other", openai_model="gpt-x").model_name() == "gpt-x"


@pytest.mark.parametrize(
    "provider, key_field, model_type, retries",
    [("anthropic", "anthropic_api_key", ChatAnthropic, 2), ("openai", "openai_api_key", ChatOpenAI, 1)],
)
def test_chat_model_follows_provider(provider, key_field, model_type, retries):
    settings = Settings(
        ai_provider=provider, ai_model="model-x", openai_model="model-x", **{key_field: SecretStr("key-not-used")}
    )

    model = build_chat_model(settings)                         # 만들기만 하고 부르지 않는다 (네트워크 없음)

    assert isinstance(model, model_type)
    assert (model.model if isinstance(model, ChatAnthropic) else model.model_name) == "model-x"
    assert model.max_retries == retries
    assert "key-not-used" not in repr(model)                   # 키가 로그 · 오류에 찍히지 않는다


def test_unknown_provider_is_rejected():
    with pytest.raises(ValueError):
        Settings(ai_provider="gemini")


class ScriptedWorker:
    """run_once 가 차례로 돌려줄 값(예외면 던짐)을 정해 둔 가짜 워커. 다 쓰면 멈춘다."""

    def __init__(self, results, stop: threading.Event):
        self._results = list(results)
        self._stop = stop
        self.calls = 0

    def run_once(self) -> bool:
        self.calls += 1
        result = self._results.pop(0)
        if not self._results:
            self._stop.set()
        if isinstance(result, Exception):
            raise result
        return result


def test_loop_keeps_going_after_errors_until_stopped():
    stop = threading.Event()
    worker = ScriptedWorker([True, ConnectionError("DB 꺼짐"), False, True], stop)

    run_forever(worker, stop, idle_seconds=0, error_seconds=0)

    assert worker.calls == 4                                   # 오류가 나도 워커가 죽지 않았다


def test_loop_does_not_start_when_already_stopped():
    stop = threading.Event()
    stop.set()
    worker = ScriptedWorker([True], stop)

    run_forever(worker, stop)

    assert worker.calls == 0


def test_build_worker_wires_parts_without_calling_outside(ai_db_url):
    settings = Settings(
        ai_database_url=SecretStr(ai_db_url),
        spring_base_url="http://spring.invalid:8080",
        internal_api_token=SecretStr("s3cret"),
        anthropic_api_key=SecretStr("sk-test-not-used"),
    )

    worker, close = build_worker(settings)
    try:
        assert isinstance(worker, Worker)
        assert set(worker._handlers) == set(JOB_INPUTS)        # 접수하는 종류는 모두 워커가 처리할 수 있다
        assert worker.run_once() is False                      # 등록부가 비어 있으면 Spring · Claude 를 부르지 않는다
    finally:
        close()
