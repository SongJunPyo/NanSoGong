"""📊 워커 LLM 지표 (app/metrics.py). 가짜 채팅 모델만 쓴다 (실제 모델 호출 없음).

지표는 프로세스 전체가 같이 쓰는 값이라, 테스트마다 다른 job_type 라벨을 써서 서로 섞이지 않게 한다.
"""

from typing import TypedDict
from uuid import uuid4

from langchain_core.language_models.fake_chat_models import FakeMessagesListChatModel
from langchain_core.messages import AIMessage, HumanMessage
from langchain_core.outputs import ChatGeneration, LLMResult
from langgraph.graph import END, START, StateGraph
from prometheus_client import REGISTRY

from app.metrics import UNKNOWN_MODEL, LlmMetrics, init_series, token_counts


def tokens(job_type: str, model: str, kind: str) -> float | None:
    return REGISTRY.get_sample_value("nansogong_llm_tokens_total", {"job_type": job_type, "model": model, "kind": kind})


def calls(job_type: str, model: str, result: str) -> float | None:
    return REGISTRY.get_sample_value("nansogong_llm_calls_total", {"job_type": job_type, "model": model, "result": result})


def seconds_count(job_type: str, model: str) -> float | None:
    return REGISTRY.get_sample_value("nansogong_llm_call_duration_seconds_count", {"job_type": job_type, "model": model})


def answer(usage: dict | None = None, response_metadata: dict | None = None) -> LLMResult:
    message = AIMessage(content="응답", usage_metadata=usage, response_metadata=response_metadata or {})
    return LLMResult(generations=[[ChatGeneration(message=message)]])


USAGE = {"input_tokens": 120, "output_tokens": 30, "total_tokens": 150}


# ---------- 콜백 하나 ----------


def test_successful_call_counts_tokens_call_and_duration():
    metrics = LlmMetrics("T_OK")
    run_id = uuid4()

    metrics.on_chat_model_start({}, [[]], run_id=run_id, metadata={"ls_model_name": "claude-haiku-5-5"})
    metrics.on_llm_end(answer(USAGE), run_id=run_id)

    assert tokens("T_OK", "claude-haiku-5-5", "input") == 120
    assert tokens("T_OK", "claude-haiku-5-5", "output") == 30
    assert calls("T_OK", "claude-haiku-5-5", "ok") == 1
    assert seconds_count("T_OK", "claude-haiku-5-5") == 1


def test_failed_call_counts_error_without_tokens():
    metrics = LlmMetrics("T_ERR")
    run_id = uuid4()

    metrics.on_chat_model_start({}, [[]], run_id=run_id, metadata={"ls_model_name": "claude-haiku-5-5"})
    metrics.on_llm_error(TimeoutError("시간 초과"), run_id=run_id)

    assert calls("T_ERR", "claude-haiku-5-5", "error") == 1
    assert calls("T_ERR", "claude-haiku-5-5", "ok") is None
    assert tokens("T_ERR", "claude-haiku-5-5", "input") is None
    assert seconds_count("T_ERR", "claude-haiku-5-5") == 1


def test_model_name_falls_back_to_response_then_unknown():
    metrics = LlmMetrics("T_MODEL")
    from_response, unknown = uuid4(), uuid4()

    metrics.on_chat_model_start({}, [[]], run_id=from_response)
    metrics.on_llm_end(answer(USAGE, {"model_name": "gpt-5-nano"}), run_id=from_response)
    metrics.on_chat_model_start({}, [[]], run_id=unknown)
    metrics.on_llm_end(answer(USAGE), run_id=unknown)

    assert calls("T_MODEL", "gpt-5-nano", "ok") == 1
    assert calls("T_MODEL", UNKNOWN_MODEL, "ok") == 1


def test_missing_usage_counts_call_but_no_tokens():
    metrics = LlmMetrics("T_NO_USAGE")
    run_id = uuid4()

    metrics.on_chat_model_start({}, [[]], run_id=run_id, metadata={"ls_model_name": "m"})
    metrics.on_llm_end(answer(None), run_id=run_id)

    assert calls("T_NO_USAGE", "m", "ok") == 1
    assert tokens("T_NO_USAGE", "m", "input") is None


def test_token_counts_boundaries():
    assert token_counts(answer(None)) == {}
    zero = {"input": 0, "output": 0, "cache_read": 0, "cache_creation": 0}
    assert token_counts(answer({"input_tokens": 0, "output_tokens": 0, "total_tokens": 0})) == zero
    two = LLMResult(generations=[[
        ChatGeneration(message=AIMessage(content="a", usage_metadata=USAGE)),
        ChatGeneration(message=AIMessage(content="b", usage_metadata=USAGE)),
    ]])
    assert token_counts(two) == {"input": 240, "output": 60, "cache_read": 0, "cache_creation": 0}


def test_cache_tokens_are_counted_inside_input():
    """LangChain 은 input_tokens 에 캐시 몫을 더해 준다 → input 은 전체, cache_* 는 그중 캐시 몫."""
    read = {"input_tokens": 1000, "output_tokens": 10, "total_tokens": 1010,
            "input_token_details": {"cache_read": 800, "cache_creation": 0}}
    # TTL 별 칸이 오면 LangChain 은 cache_creation 을 0 으로 두고 그쪽에 넣는다 (두 번 세지 않게)
    write_by_ttl = {"input_tokens": 1000, "output_tokens": 10, "total_tokens": 1010,
                    "input_token_details": {"cache_read": 0, "cache_creation": 0, "ephemeral_5m_input_tokens": 800}}
    write_plain = {"input_tokens": 1000, "output_tokens": 10, "total_tokens": 1010,
                   "input_token_details": {"cache_creation": 800}}

    assert token_counts(answer(read)) == {"input": 1000, "output": 10, "cache_read": 800, "cache_creation": 0}
    assert token_counts(answer(write_by_ttl)) == {"input": 1000, "output": 10, "cache_read": 0, "cache_creation": 800}
    assert token_counts(answer(write_plain)) == {"input": 1000, "output": 10, "cache_read": 0, "cache_creation": 800}

    metrics = LlmMetrics("T_CACHE")
    metrics.on_llm_end(answer(read, {"model_name": "m"}), run_id=uuid4())
    assert tokens("T_CACHE", "m", "cache_read") == 800 and tokens("T_CACHE", "m", "input") == 1000


def test_end_without_start_still_counts_call():
    """시작 기록이 없는 응답(콜백을 중간에 붙임)도 호출 · 토큰은 센다. 시간만 빠진다."""
    metrics = LlmMetrics("T_NO_START")

    metrics.on_llm_end(answer(USAGE, {"model_name": "m"}), run_id=uuid4())

    assert calls("T_NO_START", "m", "ok") == 1
    assert tokens("T_NO_START", "m", "output") == 30
    assert seconds_count("T_NO_START", "m") is None


def test_init_series_creates_zero_rows_before_first_call():
    """워커 시작 시 칸을 0 으로 만들어 둔다 → 첫 호출이 increase() 합계에서 빠지지 않는다."""
    init_series(["T_INIT_A", "T_INIT_B"], "claude-haiku-5-5")

    for job_type in ("T_INIT_A", "T_INIT_B"):
        assert calls(job_type, "claude-haiku-5-5", "ok") == 0
        assert calls(job_type, "claude-haiku-5-5", "error") == 0
        assert tokens(job_type, "claude-haiku-5-5", "input") == 0
        assert tokens(job_type, "claude-haiku-5-5", "output") == 0
        assert tokens(job_type, "claude-haiku-5-5", "cache_read") == 0
        assert tokens(job_type, "claude-haiku-5-5", "cache_creation") == 0
        assert seconds_count(job_type, "claude-haiku-5-5") == 0

    # 미리 만든 칸에 첫 호출이 그대로 더해진다 (같은 모델 이름 = ls_model_name)
    metrics = LlmMetrics("T_INIT_A")
    run_id = uuid4()
    metrics.on_chat_model_start({}, [[]], run_id=run_id, metadata={"ls_model_name": "claude-haiku-5-5"})
    metrics.on_llm_end(answer(USAGE), run_id=run_id)
    assert calls("T_INIT_A", "claude-haiku-5-5", "ok") == 1
    assert calls("T_INIT_B", "claude-haiku-5-5", "ok") == 0


# ---------- 그래프 실행 config 로 붙였을 때 (워커와 같은 방식) ----------


class State(TypedDict):
    question: str
    answer: str


def test_callback_in_graph_config_reaches_llm_inside_node():
    """워커처럼 graph.stream(config={"callbacks": [...]}) 로 붙이면 노드 안의 LLM 호출까지 센다."""
    model = FakeMessagesListChatModel(responses=[AIMessage(content="답", usage_metadata=USAGE)])

    def ask(state: State) -> dict:
        return {"answer": model.invoke([HumanMessage(content=state["question"])]).content}

    builder = StateGraph(State)
    builder.add_node("ask", ask)
    builder.add_edge(START, "ask")
    builder.add_edge("ask", END)
    graph = builder.compile()

    list(graph.stream({"question": "질문"}, {"callbacks": [LlmMetrics("T_GRAPH")]}, stream_mode="updates"))

    sampled = [s for m in REGISTRY.collect() if m.name == "nansogong_llm_calls" for s in m.samples
               if s.labels.get("job_type") == "T_GRAPH" and s.name.endswith("_total")]
    assert [(s.labels["result"], s.value) for s in sampled] == [("ok", 1.0)]
    model_name = sampled[0].labels["model"]
    assert tokens("T_GRAPH", model_name, "input") == 120
