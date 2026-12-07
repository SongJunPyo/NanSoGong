"""Spring 내부 API HTTP 클라이언트 (가짜 HTTP 응답, 실제 Spring 없음).

응답 예시는 Spring AgentInternalController 의 DTO 모양(PR #56, contracts/recipe-draft/)을 따른다.
"""

import json
from decimal import Decimal
from pathlib import Path
from uuid import UUID

import httpx
import pytest

from app.clients.spring import SpringRejected
from app.clients.spring_http import HttpSpringClient
from app.models.coupon import CouponCondition
from app.models.home_analysis import HomeAnalysisResult
from app.models.job import JobReport, ReportStatus
from app.models.executor import LookupProductResult
from app.models.purchase_execute import CommandToken
from app.models.purchase_item import ItemLookupRequest, ItemPlan, ItemSearchRequest
from app.models.sales_analysis import SalesAnalysisResult
from app.models.suggestion import SuggestionSave
from app.security import INTERNAL_TOKEN_HEADER
from tests.fakes import GOOD_DRAFT

CONTEXT_JSON = {
    "items": [
        {"itemId": 2, "name": "우유", "unit": "ML", "unitCost": 2.5, "costSource": "MANUAL"},
        {"itemId": 3, "name": "딸기퓨레", "unit": "ML", "unitCost": None, "costSource": None},
    ],
    "menus": [
        {
            "menuId": 10, "name": "카페라떼", "category": "커피", "price": 4500,
            "recipe": [{"itemId": 2, "itemName": "우유", "unit": "ML", "quantity": 200, "appliesTo": "ALL"}],
        }
    ],
}

VALIDATE_JSON = {
    "valid": True,
    "lines": [
        {"ok": True, "reason": None, "itemId": 2, "normalizedQty": 200.000, "unit": "ML", "unitCost": 2.5},
        {"ok": True, "reason": "NEW_ITEM", "itemId": None, "normalizedQty": 50.000, "unit": "G", "unitCost": None},
    ],
    "reasons": [],
    "totalCost": None,
    "missingCosts": [3],
}


COUPON_CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "coupon-suggest"


def coupon_example(name: str) -> dict:
    return json.loads((COUPON_CONTRACTS / name).read_text(encoding="utf-8"))


def sales_analysis_example(name: str) -> dict:
    path = Path(__file__).resolve().parents[2] / "contracts" / "sales-analysis" / name
    return json.loads(path.read_text(encoding="utf-8"))


def home_analysis_example(name: str) -> dict:
    path = Path(__file__).resolve().parents[2] / "contracts" / "home-analysis" / name
    return json.loads(path.read_text(encoding="utf-8"))


def client_with(handler) -> tuple[HttpSpringClient, list[httpx.Request]]:
    """handler(request) → httpx.Response 로 답하는 클라이언트와, 받은 요청 목록."""
    seen: list[httpx.Request] = []

    def record(request: httpx.Request) -> httpx.Response:
        seen.append(request)
        return handler(request)

    return HttpSpringClient("http://spring:8080/", "s3cret", transport=httpx.MockTransport(record)), seen


def answer(status=200, body=None):
    return lambda request: httpx.Response(status, json=body if body is not None else {})


# ---------- 요청 모양 ----------


def test_menu_suggest_context_is_read_from_its_own_path():
    # 신메뉴 맥락: 판매 분석 · 부족한 자료 코드까지 읽는다 (계약 예시 모양은 test_new_menu_contracts.py)
    body = {**CONTEXT_JSON, "sales": None, "dataGaps": ["SALES_NOT_RECEIVED"]}
    client, seen = client_with(answer(body=body))

    context = client.get_menu_suggest_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/menu-suggest-context"
    # 공용 DB에서 두 기간 판매를 집계하면 기본 10초를 넘을 수 있다. 연결 제한은 유지한다.
    assert seen[0].extensions["timeout"] == {"connect": 10.0, "read": 60.0, "write": 10.0, "pool": 10.0}
    assert context.sales is None and context.data_gaps == ["SALES_NOT_RECEIVED"]
    assert context.menus[0].category == "커피"


def test_menu_improve_context_is_read_from_its_own_path():
    # 메뉴 개선 맥락 (계약 예시 모양은 test_menu_improve_contracts.py)
    body = json.loads(
        (Path(__file__).resolve().parents[2] / "contracts" / "menu-improve" / "context.response.json").read_text(encoding="utf-8")
    )
    client, seen = client_with(answer(body=body))

    context = client.get_menu_improve_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/menu-improve-context"
    assert context.target.menu_id == 10 and context.menu_names[0] == "카페라떼"


def test_trends_are_posted_with_keywords_and_kept_as_received():
    body = {"available": False, "reason": "UNAVAILABLE", "source": "NAVER_DATALAB", "results": []}
    client, seen = client_with(answer(body=body))

    trends = client.get_trends(7, ["뱅쇼", "유자차"])

    assert seen[0].method == "POST"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/trends"
    assert json.loads(seen[0].content) == {"keywords": ["뱅쇼", "유자차"]}
    assert trends.available is False and trends.model_dump(mode="json") == body   # 조회 못 함도 200 으로 온다


# 무거운 조회는 응답을 60초까지 기다린다 (공용 DB 집계 · Spring 이 외부 API 를 기다림). 연결 제한은 10초 그대로다.
# 홈 분석 맥락이 기본 10초로 남아 날씨 · 공휴일 조회 중에 ReadTimeout 이 났다
LONG_READ_CALLS = [
    ("get_recipe_context", (7,), "/internal/ai-jobs/7/recipe-context"),
    ("get_menu_improve_context", (7,), "/internal/ai-jobs/7/menu-improve-context"),
    ("get_trends", (7, ["뱅쇼"]), "/internal/ai-jobs/7/trends"),
    ("get_item_purchase_context", (7,), "/internal/ai-jobs/7/purchase-context"),
    ("get_home_analysis_context", (7,), "/internal/ai-jobs/7/home-analysis-context"),
]


@pytest.mark.parametrize("method, args, path", LONG_READ_CALLS)
def test_heavy_reads_wait_longer_for_response(method, args, path):
    client, seen = client_with(answer(status=500))      # 응답 모양과 상관없이 보낸 요청의 제한 시간만 본다

    with pytest.raises(httpx.HTTPStatusError):
        getattr(client, method)(*args)

    assert seen[0].url.path == path
    assert seen[0].extensions["timeout"] == {"connect": 10.0, "read": 60.0, "write": 10.0, "pool": 10.0}


def test_every_call_sends_internal_token_under_job_path():
    client, seen = client_with(answer(body=CONTEXT_JSON))

    client.get_recipe_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/recipe-context"
    assert seen[0].headers[INTERNAL_TOKEN_HEADER] == "s3cret"


def test_draft_is_sent_in_camel_case_with_decimal_as_string():
    client, seen = client_with(answer(body=VALIDATE_JSON))

    client.validate_recipe(7, GOOD_DRAFT)

    sent = json.loads(seen[0].content)
    assert seen[0].url.path == "/internal/ai-jobs/7/recipe-drafts/validate"
    assert sent["menuName"] == "딸기라떼"
    assert sent["lines"][0] == {"itemId": 1, "itemName": "딸기청", "quantity": "40", "unit": "G"}   # Spring 이 문자열 수량을 받는다


def test_coupon_context_is_read_from_its_own_path():
    body = coupon_example("context.response.json")
    client, seen = client_with(answer(body=body))

    context = client.get_coupon_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/coupon-context"
    assert seen[0].extensions["timeout"] == {"connect": 10.0, "read": 60.0, "write": 10.0, "pool": 10.0}  # 공용 DB 에서 10초를 넘는다
    assert context.sales_period.received_days == 28 and len(context.sales_by_hour) == 24


def test_coupon_condition_is_sent_as_contract_and_validation_is_read():
    request = coupon_example("validate.request.json")
    client, seen = client_with(answer(body=coupon_example("validate.invalid.response.json")))

    validation = client.validate_coupon(7, CouponCondition.model_validate(request))

    assert seen[0].method == "POST"
    assert seen[0].url.path == "/internal/ai-jobs/7/coupon-conditions/validate"
    assert seen[0].extensions["timeout"]["read"] == 60.0       # 공용 DB 에서 10초를 넘는다
    assert json.loads(seen[0].content) == request          # 칸 이름 camelCase · 금액은 문자열("500")
    assert validation.valid is False and validation.issues[0].code == "LOW_MARGIN"


def purchase_example(name: str, folder: str = "purchase-suggest") -> dict:
    return json.loads((COUPON_CONTRACTS.parent / folder / name).read_text(encoding="utf-8"))


# ---------- 발주 제안 (품목 단위, #460. contracts/purchase-suggest/) ----------


def item_example(name: str) -> dict:
    return purchase_example(name)


def test_item_purchase_context_is_read_from_the_same_path():
    client, seen = client_with(answer(body=item_example("context.response.json")))

    context = client.get_item_purchase_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/purchase-context"
    assert context.item.item_id == 21 and [m.mall_key for m in context.partner_malls] == ["mall-b"]


@pytest.mark.parametrize(
    "name, model, method",
    [
        ("lookup.request.json", ItemLookupRequest, "lookup_item_product"),
        ("search.request.json", ItemSearchRequest, "search_item_products"),
    ],
)
def test_item_lookup_and_search_are_posted_as_contract_with_longer_timeout(name, model, method):
    request = item_example(name)
    lookup_result = purchase_example("result.lookup-product.succeeded.json", "executor")
    body = lookup_result if method == "lookup_item_product" else {
        **lookup_result, "type": "SEARCH_PRODUCTS", "data": {"keyword": request["payload"]["keyword"], "products": []},
    }
    client, seen = client_with(answer(body=body))

    result = getattr(client, method)(7, model.model_validate(request))

    assert seen[0].method == "POST"
    assert seen[0].url.path == "/internal/ai-jobs/7/purchase-lookups"
    assert json.loads(seen[0].content) == request          # 쇼핑몰(supplierId · mallKey)은 키를 항상 보낸다
    assert seen[0].extensions["timeout"]["read"] == 60.0       # Spring 이 실행기 결과를 기다리는 동안 끊지 않게
    assert result.status == "SUCCEEDED"


# ---------- 실행기 조회 (BROWSER, #580. contracts/purchase-suggest "실행기 조회") ----------

LOOKUP_RESULT = "result.lookup-product.succeeded.json"


@pytest.mark.parametrize(("request_name", "accepted_name", "model"), [
    ("lookup.request.json", "lookup.accepted.response.json", ItemLookupRequest),
    ("search.request.json", "search.accepted.response.json", ItemSearchRequest),
])
def test_start_item_lookup_reads_202_as_command_token(request_name, accepted_name, model):
    accepted = item_example(accepted_name)
    client, seen = client_with(answer(202, accepted))

    started = client.start_item_lookup(7, model.model_validate(item_example(request_name)))

    assert isinstance(started, CommandToken)
    assert started.command_id == UUID(accepted["commandId"]) and started.command.type == accepted["command"]["type"]
    assert (seen[0].method, seen[0].url.path) == ("POST", "/internal/ai-jobs/7/purchase-lookups")
    assert seen[0].extensions["timeout"]["read"] == 60.0       # 실행기 바쁨 재시도까지 끊지 않게


def test_start_item_lookup_reads_200_as_result():
    client, _ = client_with(answer(body=purchase_example(LOOKUP_RESULT, "executor")))

    started = client.start_item_lookup(7, ItemLookupRequest.model_validate(item_example("lookup.request.json")))

    assert isinstance(started, LookupProductResult) and started.status == "SUCCEEDED"


@pytest.mark.parametrize("accepted", [
    item_example("search.accepted.response.json"),                                     # 조회를 보냈는데 검색 명령
    {**item_example("lookup.accepted.response.json"),
     "command": {**item_example("lookup.accepted.response.json")["command"], "payload": {"productId": "P-9999"}}},
    {**item_example("lookup.accepted.response.json"), "commandId": "00000000-0000-4000-8000-000000000000"},
    {**item_example("lookup.accepted.response.json"), "expiresAt": "내일"},              # 모양이 틀림
], ids=["other-type", "other-product", "other-command-id", "bad-shape"])
def test_start_item_lookup_rejects_202_for_another_command_without_token_in_error(accepted):
    client, _ = client_with(answer(202, accepted))

    with pytest.raises(SpringRejected) as rejected:
        client.start_item_lookup(7, ItemLookupRequest.model_validate(item_example("lookup.request.json")))

    assert "example-command-token" not in str(rejected.value)


@pytest.mark.parametrize(("request_name", "accepted_name", "model", "method"), [
    ("lookup.request.json", "lookup.accepted.response.json", ItemLookupRequest, "lookup_item_product"),
    ("search.request.json", "search.accepted.response.json", ItemSearchRequest, "search_item_products"),
])
def test_finished_lookup_methods_reject_202_without_token_in_error(request_name, accepted_name, model, method):
    """그래프가 아직 쓰는 기존 메서드: 202 를 결과로 읽다가 검사 오류 글에 토큰이 남지 않게 먼저 거절한다."""
    client, _ = client_with(answer(202, item_example(accepted_name)))

    with pytest.raises(SpringRejected) as rejected:
        getattr(client, method)(7, model.model_validate(item_example(request_name)))

    assert "example-command-token" not in str(rejected.value)


def test_item_lookup_result_is_read_by_command_path():
    body = purchase_example(LOOKUP_RESULT, "executor")
    client, seen = client_with(answer(body=body))

    result = client.get_item_lookup_result(7, UUID(body["commandId"]))

    assert isinstance(result, LookupProductResult) and result.command_id == UUID(body["commandId"])
    assert (seen[0].method, seen[0].url.path) == ("GET", f"/internal/ai-jobs/7/purchase-lookups/{body['commandId']}")
    assert seen[0].extensions["timeout"]["read"] == 10.0       # 묻기는 바로 답한다 (1초 간격으로 다시 묻는다)


def test_item_lookup_result_not_yet_is_none():
    client, _ = client_with(lambda request: httpx.Response(202))         # 본문 없음

    assert client.get_item_lookup_result(7, UUID(int=1)) is None


CHECKOUT_RESULT = purchase_example("result.create-checkout.succeeded.json", "executor")


@pytest.mark.parametrize(("handler", "command_id"), [
    (answer(404, {"code": "NOT_FOUND"}), UUID(int=2)),                                       # 이 작업이 발급한 조회 명령이 아님
    (answer(body=purchase_example(LOOKUP_RESULT, "executor")), UUID(int=2)),                 # 다른 명령의 결과
    (answer(body=CHECKOUT_RESULT), UUID(CHECKOUT_RESULT["commandId"])),                      # 조회 · 검색이 아닌 결과
], ids=["not-this-job", "other-command", "not-a-lookup"])
def test_item_lookup_result_rejects_other_commands(handler, command_id):
    client, _ = client_with(handler)

    with pytest.raises(SpringRejected):
        client.get_item_lookup_result(7, command_id)


def test_command_token_is_read_from_job_and_command_path():
    body = purchase_example("token.response.json", "purchase-execute")
    client, seen = client_with(answer(body=body))

    token = client.get_command_token(7, UUID(body["commandId"]))

    assert seen[0].method == "GET"
    assert seen[0].url.path == f"/internal/ai-jobs/7/commands/{body['commandId']}/token"
    assert seen[0].headers[INTERNAL_TOKEN_HEADER] == "s3cret"
    assert token.command_token == body["commandToken"]
    assert token.command.model_dump(mode="json") == body["command"]


OTHER_ID = "00000000-0000-0000-0000-000000000000"


@pytest.mark.parametrize("change", [
    lambda body: body | {"commandId": OTHER_ID},
    lambda body: body | {"command": body["command"] | {"commandId": OTHER_ID}},
], ids=["token", "command"])
def test_token_for_another_command_is_rejected(change):
    body = purchase_example("token.response.json", "purchase-execute")
    client, _ = client_with(answer(body=change(body)))

    with pytest.raises(SpringRejected) as caught:
        client.get_command_token(7, UUID(body["commandId"]))
    assert body["commandToken"] not in str(caught.value)


@pytest.mark.parametrize("change", [
    {"expiresAt": None}, {"expiresAt": "2026-11-30T10:25:00"}, {"command": {"type": "NEW_TYPE"}},
], ids=["missing", "naive", "unknown-command"])
def test_malformed_token_response_is_rejected_without_token_in_error(change):
    body = purchase_example("token.response.json", "purchase-execute")
    client, _ = client_with(answer(body=body | change))

    # 다시 받아도 같으므로 거절로 끝낸다 (워커가 다시 시도하지 않는다)
    with pytest.raises(SpringRejected) as caught:
        client.get_command_token(7, UUID(body["commandId"]))
    assert body["commandToken"] not in str(caught.value)           # 워커가 오류를 로그에 남겨도 토큰이 없다
    assert caught.value.__suppress_context__                       # 로그 traceback 에 원래 검사 오류(입력값)가 붙지 않는다


@pytest.mark.parametrize("status", [404, 409])
def test_command_token_of_other_or_finished_command_is_rejected(status):
    client, _ = client_with(answer(status, {"code": "COMMAND_FINISHED", "message": "x"}))

    with pytest.raises(SpringRejected):
        client.get_command_token(7, UUID("3f6c1e2a-9b7d-4c58-a0e1-5d2f8b9c4e11"))


def test_item_plan_is_sent_as_contract_and_candidate_results_are_read():
    request = item_example("validate.request.json")
    client, seen = client_with(answer(body=item_example("validate.partial.response.json")))

    validation = client.validate_item_plan(7, ItemPlan.model_validate(request))

    assert seen[0].url.path == "/internal/ai-jobs/7/purchase-plans/validate"
    assert json.loads(seen[0].content) == request          # 칸 이름 camelCase · 상품 1개에 든 양은 문자열("1000")
    assert seen[0].extensions["timeout"]["read"] == 10.0
    assert validation.valid is True
    assert [(c.valid, [i.code for i in c.issues]) for c in validation.candidates] == [(False, ["ARRIVAL_TOO_LATE"]), (True, [])]


def test_sales_analysis_context_is_read_from_its_own_path():
    # 매출 AI 분석 맥락 (계약 예시 모양은 test_sales_analysis_contracts.py)
    client, seen = client_with(answer(body=sales_analysis_example("context.response.json")))

    context = client.get_sales_analysis_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/sales-analysis-context"
    # 공용 DB에서 두 기간을 집계하면 기본 10초를 넘을 수 있다. 연결 제한은 유지한다.
    assert seen[0].extensions["timeout"] == {"connect": 10.0, "read": 60.0, "write": 10.0, "pool": 10.0}
    assert seen[0].headers["X-Sales-Workflow-Version"] == "1"
    assert context.sales.missing == ["EXPENSE_UNCONFIRMED", "COMPARE_EXPENSE_UNCONFIRMED"]
    assert context.pending_suggestions[0].suggestion_id == 123


def test_analysis_result_is_sent_as_contract():
    request = sales_analysis_example("result.request.json")
    client, seen = client_with(answer(body=request))        # Spring 은 저장한 결과를 그대로 돌려준다

    client.save_analysis_result(7, SalesAnalysisResult.model_validate(request))

    assert seen[0].method == "POST"
    assert seen[0].url.path == "/internal/ai-jobs/7/analysis-result"
    assert seen[0].extensions["timeout"]["read"] == 10.0
    assert json.loads(seen[0].content) == request          # from · comparePeriod · suggestionId null 까지 예시 그대로


def test_home_analysis_context_is_read_from_its_own_path():
    # 홈 AI 운영 분석 맥락 (계약 예시 모양은 test_home_analysis_contracts.py)
    client, seen = client_with(answer(body=home_analysis_example("context.response.json")))

    context = client.get_home_analysis_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/home-analysis-context"
    assert context.home.missing == ["INVENTORY_NOT_INITIALIZED"]
    assert context.pending_suggestions[1].status == "NEEDS_FIX"


def test_home_analysis_result_is_sent_as_contract():
    request = home_analysis_example("result.request.json")
    client, seen = client_with(answer(body=request))        # Spring 은 저장한 결과를 그대로 돌려준다

    client.save_home_analysis_result(7, HomeAnalysisResult.model_validate(request))

    assert seen[0].method == "POST"
    assert seen[0].url.path == "/internal/ai-jobs/7/home-analysis-result"
    assert json.loads(seen[0].content) == request          # businessDate · suggestionId null · relatedSuggestionId null 까지 예시 그대로


def test_report_body():
    client, seen = client_with(answer(body={"jobId": 7, "applied": True, "status": "RUNNING", "lastReportSeq": 1}))

    client.report(7, JobReport(seq=1, step="LOAD_CONTEXT", status=ReportStatus.RUNNING))

    sent = json.loads(seen[0].content)
    assert seen[0].url.path == "/internal/ai-jobs/7/reports"
    assert (sent["seq"], sent["step"], sent["status"]) == (1, "LOAD_CONTEXT", "RUNNING")


# ---------- 응답 읽기 ----------


def test_context_response_is_read_ignoring_extra_fields():
    client, _ = client_with(answer(body=CONTEXT_JSON))

    context = client.get_recipe_context(7)

    assert [i.item_id for i in context.items] == [2, 3]
    assert context.items[0].unit_cost == Decimal("2.5") and context.items[1].unit_cost is None


def test_validation_response_is_read():
    client, _ = client_with(answer(body=VALIDATE_JSON))

    validation = client.validate_recipe(7, GOOD_DRAFT)

    assert validation.valid is True and validation.missing_costs == [3]
    assert validation.lines[1].reason == "NEW_ITEM" and validation.lines[1].item_id is None


def test_saved_suggestion_is_read():
    client, seen = client_with(answer(body={"suggestionId": 500, "version": 2}))
    suggestion = SuggestionSave(workflow_key="MENU:7", suggestion_type="MENU", title="딸기라떼 레시피 초안", payload={}, evidence={})

    saved = client.save_suggestion(7, suggestion)

    assert (saved.suggestion_id, saved.version) == (500, 2)
    assert json.loads(seen[0].content)["suggestionType"] == "MENU"


# ---------- 오류 구분 ----------


@pytest.mark.parametrize("status", [400, 404, 409])
def test_refusals_are_spring_rejected(status):
    client, _ = client_with(answer(status, {"message": "이미 끝난 작업입니다"}))

    with pytest.raises(SpringRejected) as error:
        client.report(7, JobReport(seq=1, step="SAVE", status=ReportStatus.SUCCEEDED))

    assert "이미 끝난" not in str(error.value)                 # 응답 본문은 예외 메시지에 넣지 않는다


@pytest.mark.parametrize("status", [401, 500, 503])
def test_retryable_errors_are_not_rejections(status):
    client, _ = client_with(answer(status))

    with pytest.raises(httpx.HTTPStatusError):
        client.get_recipe_context(7)


def test_connection_error_is_raised_for_retry():
    def refuse(request):
        raise httpx.ConnectError("연결 거부", request=request)

    client, _ = client_with(refuse)

    with pytest.raises(httpx.ConnectError):
        client.get_recipe_context(7)
