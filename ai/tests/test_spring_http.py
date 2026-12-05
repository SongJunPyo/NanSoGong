"""Spring 내부 API HTTP 클라이언트 (가짜 HTTP 응답, 실제 Spring 없음).

응답 예시는 Spring AgentInternalController 의 DTO 모양(PR #56, contracts/recipe-draft/)을 따른다.
"""

import json
from decimal import Decimal
from pathlib import Path

import httpx
import pytest

from app.clients.spring import SpringRejected
from app.clients.spring_http import HttpSpringClient
from app.models.coupon import CouponCondition
from app.models.home_analysis import HomeAnalysisResult
from app.models.job import JobReport, ReportStatus
from app.models.purchase import ProductLookupRequest, ProductSearchRequest, PurchasePlan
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
    ("get_purchase_context", (7,), "/internal/ai-jobs/7/purchase-context"),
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


def test_purchase_context_is_read_from_its_own_path():
    client, seen = client_with(answer(body=purchase_example("context.response.json")))

    context = client.get_purchase_context(7)

    assert seen[0].method == "GET"
    assert seen[0].url == "http://spring:8080/internal/ai-jobs/7/purchase-context"
    assert context.supplier.supplier_id == 3 and len(context.items) == 3


def test_product_lookup_is_posted_as_contract_with_longer_timeout():
    request = purchase_example("lookup.request.json")
    client, seen = client_with(answer(body=purchase_example("result.lookup-product.succeeded.json", "executor")))

    result = client.lookup_product(7, ProductLookupRequest.model_validate(request))

    assert seen[0].method == "POST"
    assert seen[0].url.path == "/internal/ai-jobs/7/purchase-lookups"
    assert json.loads(seen[0].content) == request
    assert seen[0].extensions["timeout"]["read"] == 60.0       # Spring 이 실행기 결과를 기다리는 동안 끊지 않게
    assert result.data.product_id == "P-1001" and result.data.in_stock is True


def test_product_search_is_posted_to_the_same_path_as_lookup():
    request = purchase_example("search.request.json")
    lookup_result = purchase_example("result.lookup-product.succeeded.json", "executor")
    products = [{"productId": "P-2001", "name": "원두 1kg", "sellerName": "라마바 로스터리", "price": 24500, "shippingFee": 2500, "inStock": True}]
    body = {**lookup_result, "type": "SEARCH_PRODUCTS", "data": {"keyword": request["payload"]["keyword"], "products": products}}
    client, seen = client_with(answer(body=body))

    result = client.search_products(7, ProductSearchRequest.model_validate(request))

    assert seen[0].method == "POST"
    assert seen[0].url.path == "/internal/ai-jobs/7/purchase-lookups"
    assert json.loads(seen[0].content) == request
    assert seen[0].extensions["timeout"]["read"] == 60.0
    assert result.data.products[0].product_id == "P-2001"


def test_alternative_supplier_search_sends_supplier_id_in_body():
    # #422: 대안 쇼핑몰 검색은 같은 주소에 supplierId 만 더한다. 주소 · 기다림은 같다
    request = {**purchase_example("search.request.json"), "supplierId": 5}
    lookup_result = purchase_example("result.lookup-product.succeeded.json", "executor")
    body = {**lookup_result, "type": "SEARCH_PRODUCTS", "data": {"keyword": request["payload"]["keyword"], "products": []}}
    client, seen = client_with(answer(body=body))

    client.search_products(7, ProductSearchRequest.model_validate(request))

    assert seen[0].url.path == "/internal/ai-jobs/7/purchase-lookups"
    assert json.loads(seen[0].content) == request
    assert seen[0].extensions["timeout"]["read"] == 60.0


def test_purchase_plan_is_sent_as_contract_and_validation_is_read():
    request = purchase_example("validate.request.json")
    client, seen = client_with(answer(body=purchase_example("validate.invalid.response.json")))

    validation = client.validate_purchase_plan(7, PurchasePlan.model_validate(request))

    assert seen[0].url.path == "/internal/ai-jobs/7/purchase-plans/validate"
    assert json.loads(seen[0].content) == request          # 칸 이름 camelCase · 상품 1개에 든 양은 문자열("1000")
    assert seen[0].extensions["timeout"]["read"] == 10.0
    assert validation.valid is False and validation.issues[0].code == "PRICE_LIMIT_EXCEEDED"


# ---------- 품목 단위 발주 제안 (#460 초안, contracts/purchase-suggest/item/): 주소 · 기다림은 같고 모양만 다르다 ----------


def item_example(name: str) -> dict:
    return purchase_example(name, "purchase-suggest/item")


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
