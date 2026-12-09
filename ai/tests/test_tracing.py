"""LangSmith 추적: 민감정보 지우기 · 루트 실행 ID 를 Spring 보고에 싣기 (네트워크 없음, 가짜 Client 가 요청을 기록).

실제 LangSmith 서버로 보내는 것은 여기서 확인하지 않는다.
"""

import json
from decimal import Decimal

import pytest
from langchain_core.runnables import RunnableLambda
from langsmith import Client
from pydantic import SecretStr

from app.config import Settings
from app.jobs.handlers import NewMenuSuggestHandler, PurchaseSuggestHandler, RecipeDraftHandler
from app.jobs.worker import Worker
from app.models.job import JobAccept, JobType
from app.models.new_menu import MenuSuggestContext, TrendResult
from app.models.recipe import ContextItem, RecipeContext
from app.tracing import REDACTED, Tracing, make_client, mask, tracing_from_settings
from app.worker import missing_settings
from tests import purchase_item_fakes
from tests.fakes import GOOD_DRAFT, NEW_MENU_DRAFT, VALID, FakeSpring, FakeWriter

PHONE = "010-1234-5678"
FAKE_API_KEY = "lsv2_pt_fake_key_for_test"


# ---------- mask: 키 이름으로 지우기 ----------


def test_mask_removes_values_under_sensitive_keys_in_any_spelling():
    data = {
        "password": "p",
        "apiKey": "k",
        "api_key": "k",
        "Authorization": "Bearer x",
        "phoneNumber": "p",
        "businessNumber": "b",
        "deliveryAddress": "d",
        "refresh_token": "t",
        "nested": [{"cookie": "c", "menuName": "딸기라떼"}],
        "sellerName": "s",
        "seller_name": "s",
    }

    masked = mask(data)

    for key in ("password", "apiKey", "api_key", "Authorization", "phoneNumber", "businessNumber",
                "deliveryAddress", "refresh_token", "sellerName", "seller_name"):
        assert masked[key] == REDACTED, key
    assert masked["nested"] == [{"cookie": REDACTED, "menuName": "딸기라떼"}]


def test_mask_drops_auth_section_and_secret_prefixed_keys_whole():
    masked = mask({"auth": {"otp": "123456", "loginId": "owner"}, "secret_session": {"a": 1}, "step": "ORDER"})

    assert masked == {"auth": REDACTED, "secret_session": REDACTED, "step": "ORDER"}


# ---------- mask: 글 속에서 지우기 ----------


def test_mask_removes_personal_info_and_keys_inside_text():
    text = (
        f"사장님 {PHONE} / 01098765432 / 사업자 123-45-67890 / owner@example.com"
        " / sk-ant-api03-abcDEF / Bearer abc.def / lsv2_pt_abc"
    )

    masked = mask({"content": text})["content"]

    for leaked in (PHONE, "01098765432", "123-45-67890", "owner@example.com", "sk-ant-api03", "abc.def", "lsv2_pt"):
        assert leaked not in masked, leaked
    assert masked.startswith("사장님 [REDACTED_PHONE]")


def test_mask_keeps_business_values_needed_for_debugging():
    data = {"menuName": "딸기라떼", "lines": [{"itemId": 1, "quantity": Decimal("40.5"), "unit": "G"}], "valid": True}

    masked = mask(data)

    assert masked == {"menuName": "딸기라떼", "lines": [{"itemId": 1, "quantity": "40.5", "unit": "G"}], "valid": True}


def test_mask_does_not_change_the_original():
    data = {"password": "p", "items": [{"phone": PHONE}]}

    mask(data)

    assert data == {"password": "p", "items": [{"phone": PHONE}]}


def test_mask_reads_pydantic_models_as_json():
    item = ContextItem(item_id=1, name=f"딸기청 {PHONE}", unit="G")

    assert mask(item) == {"itemId": 1, "name": "딸기청 [REDACTED_PHONE]", "unit": "G", "unitCost": None}


# ---------- 켜기 · 끄기 ----------


def test_tracing_is_off_by_default_and_adds_nothing():
    tracing = tracing_from_settings(Settings())

    run = tracing.start(name="RECIPE_DRAFT", tags=["recipe"], metadata={"jobId": 1})

    assert tracing.enabled is False
    assert run.trace_id is None and run.config == {}


def test_tracing_turns_on_with_settings():
    settings = Settings(langsmith_tracing=True, langsmith_api_key=SecretStr(FAKE_API_KEY))

    assert tracing_from_settings(settings).enabled is True


def test_worker_needs_langsmith_key_only_when_tracing_is_on():
    base = dict(
        ai_database_url=SecretStr("postgresql://x"),
        spring_base_url="http://app:8080",
        internal_api_token=SecretStr("t"),
        anthropic_api_key=SecretStr("sk-test"),
    )

    assert missing_settings(Settings(**base)) == []
    assert missing_settings(Settings(**base, langsmith_tracing=True)) == ["LANGSMITH_API_KEY"]


# ---------- 워커 흐름: 실제 등록부 + 가짜 Spring · 가짜 LLM · 가짜 LangSmith ----------


class RecordingClient(Client):
    """LangSmith 로 보내는 요청을 네트워크 대신 기록한다. 민감정보 지우기는 실제 Client 그대로 돈다."""

    def __init__(self, **kwargs):
        super().__init__(**kwargs)
        self.sent: list[dict] = []

    def request_with_retries(self, method, pathname, *args, **kwargs):
        body = (kwargs.get("request_kwargs") or {}).get("data")
        if isinstance(body, (bytes, bytearray)):
            body = body.decode("utf-8")
        if body:
            self.sent.append(json.loads(body))

        class Ok:
            status_code = 200

            def json(self):
                return {}

            def raise_for_status(self):
                return None

        return Ok()


@pytest.fixture
def recording(monkeypatch) -> tuple[Tracing, RecordingClient]:
    """make_client 가 만드는 Client(민감정보 지우기 설정 그대로)를 기록용으로 바꿔 끼운다."""
    monkeypatch.setattr("app.tracing.Client", RecordingClient)
    client = make_client(FAKE_API_KEY, api_url="http://langsmith.invalid", auto_batch_tracing=False)
    return Tracing(client, "nansogong-test"), client


class SpringWithPersonalInfo(FakeSpring):
    """품목 이름에 전화번호가 섞여 온 매장 (추적에 남으면 안 된다)."""

    def get_recipe_context(self, job_id: int) -> RecipeContext:
        context = super().get_recipe_context(job_id)
        first = context.items[0].model_copy(update={"name": f"딸기청 (거래처 {PHONE})"})
        return context.model_copy(update={"items": [first, *context.items[1:]]})


def run_traced_job(registry, checkpointer, tracing):
    registry.accept(
        JobAccept(job_id=7, job_type=JobType.RECIPE_DRAFT, workflow_key="MENU:7", input={"menuName": "딸기라떼"})
    )
    spring = SpringWithPersonalInfo([VALID])
    handlers = {JobType.RECIPE_DRAFT: RecipeDraftHandler(spring, FakeWriter([GOOD_DRAFT]))}
    worker = Worker(registry, handlers, spring, checkpointer, "worker-a", tracing)
    worker.run_once()
    tracing.flush()
    return spring


def test_root_run_id_is_reported_to_spring_and_saved_with_suggestion(registry, checkpointer, recording):
    tracing, client = recording

    spring = run_traced_job(registry, checkpointer, tracing)

    trace_ids = {report.langsmith_trace_id for _, report in spring.reports}
    assert len(trace_ids) == 1 and None not in trace_ids          # 모든 보고에 같은 실행 ID
    trace_id = trace_ids.pop()
    assert spring.saved[0].langsmith_trace_id == trace_id
    root = [run for run in client.sent if run.get("id") == trace_id and run.get("parent_run_id") is None]
    assert root, "루트 실행이 LangSmith 로 가지 않았다"


def test_root_run_carries_tag_and_job_metadata(registry, checkpointer, recording):
    tracing, client = recording

    spring = run_traced_job(registry, checkpointer, tracing)

    trace_id = spring.reports[0][1].langsmith_trace_id
    root = next(run for run in client.sent if run.get("id") == trace_id and run.get("tags"))
    assert root["name"] == "RECIPE_DRAFT"
    assert root["tags"] == ["recipe"]
    metadata = root["extra"]["metadata"]
    assert (metadata["jobId"], metadata["workflowKey"], metadata["graphVersion"]) == (7, "MENU:7", "recipe-draft/21")


def test_nothing_sensitive_reaches_langsmith(registry, checkpointer, recording, monkeypatch):
    monkeypatch.setenv("LANGSMITH_API_KEY", FAKE_API_KEY)          # 환경변수가 실행 정보로 딸려 가지 않는지도 본다
    tracing, client = recording

    run_traced_job(registry, checkpointer, tracing)

    sent = json.dumps(client.sent, ensure_ascii=False)
    assert "딸기청" in sent                                        # 노드 입출력이 실제로 추적됐다
    assert PHONE not in sent
    assert "[REDACTED_PHONE]" in sent
    assert FAKE_API_KEY not in sent


def test_error_message_and_metadata_are_masked_too(recording):
    # 형식 오류 같은 예외 문장에는 모델 출력 · 입력 값이 섞인다 (#563)
    tracing, client = recording
    run = tracing.start(name="FAIL", tags=["test"], metadata={"memo": f"거래처 {PHONE}"})

    def fail(_):
        raise ValueError(f"형식 오류: 연락처 {PHONE}")

    with pytest.raises(ValueError):
        RunnableLambda(fail).invoke({}, run.config)
    tracing.flush()

    errors = [sent["error"] for sent in client.sent if sent.get("error")]
    metadata = [sent["extra"]["metadata"] for sent in client.sent if (sent.get("extra") or {}).get("metadata")]
    assert errors and metadata                                    # 오류 · 메타데이터가 실제로 추적됐다
    assert PHONE not in json.dumps(errors + metadata, ensure_ascii=False)
    assert all("[REDACTED_PHONE]" in error for error in errors)
    assert all(meta["memo"] == "거래처 [REDACTED_PHONE]" for meta in metadata)


def test_reports_have_no_trace_id_when_tracing_is_off(registry, checkpointer):
    spring = run_traced_job(registry, checkpointer, Tracing())

    assert {report.langsmith_trace_id for _, report in spring.reports} == {None}
    assert spring.saved[0].langsmith_trace_id is None


def test_nothing_sensitive_reaches_langsmith_from_new_menu_job(registry, checkpointer, recording):
    # 신메뉴는 맥락(메뉴 이름 · 판매 분석)과 트렌드 응답이 더 지나간다. 그 칸에 섞인 전화번호도 지워져야 한다
    tracing, client = recording
    context = MenuSuggestContext.model_validate(
        {
            "items": [{"itemId": i, "name": f"품목{i}", "unit": "G"} for i in (1, 2, 3)],
            "menus": [{"menuId": 10, "name": f"단골 {PHONE} 세트", "category": "커피"}],
            "sales": {
                "from": "2026-11-02", "to": "2026-11-29", "previousFrom": "2026-10-05", "previousTo": "2026-11-01",
                "received": True, "previousReceived": True,
                "popular": [{"menuId": 10, "menuName": f"단골 {PHONE} 세트", "quantity": 3}], "poor": [],
            },
        }
    )
    spring = FakeSpring([VALID], context=context)
    spring.trends = TrendResult.model_validate({"available": True, "results": [{"keyword": f"문의 {PHONE}", "data": []}]})
    registry.accept(JobAccept(job_id=8, job_type=JobType.NEW_MENU_SUGGEST, workflow_key="NEW_MENU:8", input={}))
    handlers = {JobType.NEW_MENU_SUGGEST: NewMenuSuggestHandler(spring, FakeWriter([NEW_MENU_DRAFT]))}

    Worker(registry, handlers, spring, checkpointer, "worker-a", tracing).run_once()
    tracing.flush()

    assert spring.saved, "신메뉴 제안이 저장되지 않았다"
    sent = json.dumps(client.sent, ensure_ascii=False)
    assert "단골" in sent and "문의" in sent                       # 맥락 · 트렌드가 실제로 추적됐다
    assert PHONE not in sent


def test_seller_names_do_not_reach_langsmith_from_purchase_job(registry, checkpointer, recording):
    # 발주 제안은 상품 조회 결과 · 계획 · 제안에 판매자 이름이 지나간다 (개인 판매자면 실명일 수 있다)
    tracing, client = recording
    registry.accept(
        JobAccept(job_id=9, job_type=JobType.PURCHASE_SUGGEST, workflow_key="purchase:store:1:item:21:0", input={})
    )
    keyword = purchase_item_fakes.KEYWORD
    spring = purchase_item_fakes.FakeItemSpring(
        products={"main": {                                     # 지정 상품 품절 → 같은 쇼핑몰의 다른 판매자 상품이 대안이다
            "P-1001": purchase_item_fakes.lookup("P-1001", **purchase_item_fakes.OUT_OF_STOCK),
            "P-2001": purchase_item_fakes.lookup("P-2001", name="산토스 원두 1kg 실속", sellerName="가나다 로스터리"),
        }},
        searches={"main": {keyword: purchase_item_fakes.search(keyword, purchase_item_fakes.summary("P-2001"))}},
    )
    handlers = {JobType.PURCHASE_SUGGEST: PurchaseSuggestHandler(spring, purchase_item_fakes.FakePicker([["P-2001"]]))}

    Worker(registry, handlers, spring, checkpointer, "worker-a", tracing).run_once()
    tracing.flush()

    # 조회 결과(지정 상품 · 대안) · 검색 결과에 나온 판매자 셋. 제안에는 대안의 판매자가 그대로 저장된다
    sellers = {purchase_item_fakes.lookup("P-1001").data.seller_name, "가나다 로스터리", purchase_item_fakes.summary("P-2001")["sellerName"]}
    assert {candidate["sellerName"] for candidate in spring.saved[0].payload["candidates"]} == {"가나다 로스터리"}
    sent = json.dumps(client.sent, ensure_ascii=False)
    assert "산토스 원두 1kg 실속" in sent                          # 노드 입출력이 실제로 추적됐다
    assert not any(seller in sent for seller in sellers)
    root = next(run for run in client.sent if run.get("parent_run_id") is None and run.get("tags"))
    assert (root["name"], root["tags"]) == ("PURCHASE_SUGGEST", ["purchase-suggest"])
