"""품목 단위 발주 제안 그래프 (#460): 지정 상품 확인 → 쇼핑몰마다 대안 찾기 → 총비용 순 후보 2개 → 검증 → 저장.

가짜 Spring · 가짜 선택기만 쓴다 (실제 모델 · 쇼핑몰 · Spring 호출 없음).
"""

import json
from pathlib import Path
from typing import Any
from uuid import UUID

import pytest
from langchain_core.exceptions import OutputParserException
from langgraph.checkpoint.memory import MemorySaver

from app.graphs.purchase import MAX_CANDIDATE_LOOKUPS, MAX_CANDIDATES_SHOWN, CandidatePickError, LlmCandidatePicker
from app.graphs.purchase_item import GRAPH_VERSION, MAX_PARTNER_MALLS, build_item_purchase_graph
from app.item_lookups import ItemLookups
from app.models.purchase_execute import CommandToken
from app.models.purchase_item import ItemPurchasePayload
from tests.fake_browser import COMMAND_ID, FakeBrowser, executor_transport
from tests.test_purchase_graph import FakeChatModel
from tests.purchase_item_fakes import (
    CONTEXT,
    CONTEXT_JSON,
    KEYWORD,
    OUT_OF_STOCK,
    START_INPUT,
    FakeItemSpring,
    FakePicker,
    context,
    failed,
    load,
    lookup,
    run,
    search,
    search_failed,
    summary,
)

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "purchase-suggest"
COFFEE = lookup("P-1001")                                # 지정 상품: 23,000 × 10 + 배송비 3,000 = 233,000 (12-01 도착)
SAME_MALL = lookup("P-2001", name="브라질 산토스 원두 1kg", sellerName="라마바 로스터리", price=24500, shippingFee=2500,
                   expectedDeliveryDate="2026-12-04")      # 247,500
SAME_MALL_2 = lookup("P-2003", name="산토스 원두 1kg 실속", price=25000, shippingFee=0)    # 250,000
PARTNER = lookup("B-3101", name="산토스 원두 1kg", sellerName="차카타 커피", price=23800, shippingFee=3000,
                 expectedDeliveryDate="2026-12-05")        # 241,000 (가장 쌈)


def out_of_stock_spring(**changes) -> FakeItemSpring:
    """지정 상품 품절. 주 거래처에 대안 2개 · 제휴몰(mall-b)에 대안 1개."""
    return FakeItemSpring(
        products={
            "main": {"P-1001": lookup("P-1001", **OUT_OF_STOCK), "P-2001": SAME_MALL, "P-2003": SAME_MALL_2},
            "mall-b": {"B-3101": PARTNER},
        },
        searches={
            "main": {KEYWORD: search(KEYWORD, summary("P-1001"), summary("P-2001"), summary("P-2003"))},
            "mall-b": {KEYWORD: search(KEYWORD, summary("B-3101"))},
        },
        **changes,
    )


def saved_payload(spring: FakeItemSpring) -> ItemPurchasePayload:
    [saved] = spring.saved
    return ItemPurchasePayload.model_validate(saved.payload)


# ---------- 지정 상품을 쓸 수 있으면 후보는 그것 하나 ----------


def test_usable_designated_product_is_the_only_candidate():
    spring = FakeItemSpring(products={"main": {"P-1001": COFFEE}})

    state = run(spring)

    assert state["outcome"] == "SAVED" and state["suggestion_id"] == 700
    assert spring.calls == [("main", "P-1001")]                       # 대안을 찾지 않는다
    [saved] = spring.saved
    assert saved.workflow_key == START_INPUT["workflow_key"]
    assert (saved.title, saved.summary) == ("원두 발주", None)
    payload = saved_payload(spring)
    assert payload.designated.model_dump() == {"supplierId": 3, "productRef": "P-1001", "outcome": "OK"}
    [line] = payload.candidates
    assert (line.supplier_id, line.mall_key, line.product_ref, line.qty, line.alternative) == (3, None, "P-1001", 10, None)
    assert (line.line_amount, line.total_amount) == (230000, 233000)
    assert saved.evidence["need"] == load("suggestion.request.json")["evidence"]["need"]   # 계약 예시와 같은 모양 (수량은 문자열)
    assert saved.evidence["dropped"] == []
    assert saved.generation_context["graphVersion"] == GRAPH_VERSION == "purchase-suggest/3"
    assert saved.generation_context["validations"] == 1


# ---------- 대안: 주 거래처 · 제휴몰을 모두 찾고 싼 2개 ----------


def test_out_of_stock_searches_every_mall_and_keeps_cheapest_two():
    spring = out_of_stock_spring()
    picker = FakePicker([["P-2001", "P-2003"], ["B-3101"]])

    state = run(spring, picker)

    assert state["outcome"] == "SAVED"
    assert spring.calls == [
        ("main", "P-1001"),
        ("main", f"검색:{KEYWORD}"), ("main", "P-2001"), ("main", "P-2003"),
        ("mall-b", f"검색:{KEYWORD}"), ("mall-b", "B-3101"),
    ]
    payload = saved_payload(spring)
    assert payload.designated.outcome == "OUT_OF_STOCK"
    assert [(c.mall(), c.product_ref, c.total_amount) for c in payload.candidates] == [
        (("mall", "mall-b"), "B-3101", 241000),                     # 제휴몰이 더 싸서 추천
        (("supplier", 3), "P-2001", 247500),
    ]
    assert all(c.alternative.model_dump() == {"reason": "OUT_OF_STOCK", "designatedProductRef": "P-1001"}
               for c in payload.candidates)
    assert [line["productRef"] for line in state["spares"]] == ["P-2003"]   # 남은 것은 예비
    assert "품절" in spring.saved[0].summary and "○○컬리" in spring.saved[0].summary
    # 자동 대안 제안은 후보가 모두 대안이라 C1 = 가장 싼 대안 = 화면의 "추천"
    assert "추천: ○○컬리 (배송비 포함 가장 쌈)" in spring.saved[0].summary


def test_designated_product_is_not_shown_again_in_main_mall():
    spring = out_of_stock_spring()
    picker = FakePicker([["P-2001"], ["B-3101"]])

    run(spring, picker)

    assert picker.asked == [("원두", ["P-2001", "P-2003"]), ("원두", ["B-3101"])]


def test_picker_sees_only_product_numbers_and_names():
    # 가격 · 판매자는 선택기(LLM)에 보내지 않는다 (판매자는 개인 실명일 수 있다)
    spring = out_of_stock_spring()
    picker = FakePicker([["P-2001"], ["B-3101"]])

    run(spring, picker)

    _, shown = picker.received[0]
    assert all(set(view.model_dump()) == {"productId", "name"} for view in shown)


def test_product_not_found_is_a_reason_to_search():
    spring = out_of_stock_spring()
    spring._products["main"]["P-1001"] = failed("FAILED", "PRODUCT_NOT_FOUND")

    state = run(spring, FakePicker([["P-2001"], ["B-3101"]]))

    assert state["outcome"] == "SAVED" and saved_payload(spring).designated.outcome == "PRODUCT_NOT_FOUND"


def test_no_designated_product_searches_by_keyword():
    config = {**CONTEXT_JSON["item"]["purchaseConfig"], "productRef": None, "optionId": None}
    spring = out_of_stock_spring(context=context(item={"purchaseConfig": config}))

    state = run(spring, FakePicker([["P-2001"], ["B-3101"]]))

    assert state["outcome"] == "SAVED"
    assert spring.calls[0] == ("main", f"검색:{KEYWORD}")             # 조회할 지정 상품이 없다
    payload = saved_payload(spring)
    assert payload.designated.model_dump() == {"supplierId": 3, "productRef": None, "outcome": "NO_DESIGNATED_PRODUCT"}
    assert all(c.alternative.designated_product_ref is None for c in payload.candidates)


def test_only_one_usable_alternative_gives_one_candidate():
    spring = out_of_stock_spring()

    state = run(spring, FakePicker([[], ["B-3101"]]))                 # 주 거래처에서는 고른 것이 없음

    assert state["outcome"] == "SAVED"
    assert [c.product_ref for c in saved_payload(spring).candidates] == ["B-3101"]


def test_registered_partner_mall_is_asked_by_supplier_id():
    partners = [{"mallKey": "mall-b", "name": "○○컬리", "supplierId": 5}]
    spring = out_of_stock_spring(context=context(partnerMalls=partners))
    spring._products[5], spring._searches[5] = spring._products.pop("mall-b"), spring._searches.pop("mall-b")

    run(spring, FakePicker([[], ["B-3101"]]))

    assert (5, f"검색:{KEYWORD}") in spring.calls
    [line] = saved_payload(spring).candidates
    assert (line.supplier_id, line.mall_key) == (5, None)


def test_partner_malls_are_searched_up_to_the_limit():
    partners = [{"mallKey": f"mall-{n}", "name": f"몰{n}", "supplierId": None} for n in range(MAX_PARTNER_MALLS + 1)]
    spring = out_of_stock_spring(context=context(partnerMalls=partners))

    state = run(spring, FakePicker([[]]))                             # 주 거래처에서 고른 것 없음, 제휴몰은 검색 결과 없음

    searched = [mall for mall, call in spring.calls if call.startswith("검색:")]
    assert searched == ["main", *[f"mall-{n}" for n in range(MAX_PARTNER_MALLS)]]
    assert state["outcome"] == "NO_PLAN"


def test_picker_error_skips_only_that_mall():
    spring = out_of_stock_spring()

    state = run(spring, FakePicker([CandidatePickError("형식 오류"), ["B-3101"]]))

    assert state["outcome"] == "SAVED"
    assert [c.product_ref for c in saved_payload(spring).candidates] == ["B-3101"]


def test_unusable_alternatives_are_skipped():
    # 필요일(12-05)보다 늦음 · 1g 당 최대 가격(26원) 초과 · 그사이 품절은 후보가 아니다
    spring = out_of_stock_spring()
    spring._products["main"]["P-2001"] = lookup("P-2001", expectedDeliveryDate="2026-12-06")
    spring._products["main"]["P-2003"] = lookup("P-2003", price=27000)
    spring._products["mall-b"]["B-3101"] = lookup("B-3101", **OUT_OF_STOCK)

    state = run(spring, FakePicker([["P-2001", "P-2003"], ["B-3101"]]))

    assert state["outcome"] == "NO_PLAN"
    assert spring.validated == [] and spring.saved == []


# ---------- 검색 결과 · 선택기 답 다루기 ----------


def main_search_spring(*found: dict, products: dict | None = None, **changes) -> FakeItemSpring:
    """지정 상품 품절. 주 거래처 검색 결과는 found, 제휴몰에는 검색 결과가 없다."""
    return FakeItemSpring(
        products={"main": {"P-1001": lookup("P-1001", **OUT_OF_STOCK), **(products or {})}},
        searches={"main": {KEYWORD: search(KEYWORD, *found)}},
        **changes,
    )


def test_picker_answer_is_filtered_and_capped():
    alternatives = {f"P-200{n}": lookup(f"P-200{n}", name=f"원두 {n}") for n in range(1, 6)}
    spring = main_search_spring(summary("P-1001"), *[summary(ref) for ref in alternatives], products=alternatives)
    picker = FakePicker([["P-9999", "P-1001", {"productId": "P-2005"}, None, "P-2001", "P-2001", "P-2002", "P-2003", "P-2004"]])

    run(spring, picker)

    # 검색 결과에 없는 번호 · 지정 상품 · 글자가 아닌 값 · 중복은 버리고, 조회는 한도까지만
    assert MAX_CANDIDATE_LOOKUPS == 3
    assert [call for mall, call in spring.calls if mall == "main"] == ["P-1001", f"검색:{KEYWORD}", "P-2001", "P-2002", "P-2003"]


@pytest.mark.parametrize("answer", [[], ["P-9999"], None, "P-2001", [["P-2001"]]])
def test_unusable_picker_answer_looks_up_nothing(answer):
    spring = main_search_spring(summary("P-2001"), products={"P-2001": SAME_MALL})

    state = run(spring, FakePicker([answer]))

    assert state["outcome"] == "NO_PLAN"
    assert ("main", "P-2001") not in spring.calls                     # 답을 짐작해서 조회하지 않는다


def test_blank_keyword_and_name_skip_the_search():
    blank_config = CONTEXT.item.purchase_config.model_copy(update={"search_keyword": "  "})
    blank_item = CONTEXT.item.model_copy(update={"name": " ", "purchase_config": blank_config})
    spring = main_search_spring(context=CONTEXT.model_copy(update={"item": blank_item}))

    state = run(spring)

    assert state["outcome"] == "NO_PLAN"
    assert spring.calls == [("main", "P-1001")]                       # 어느 쇼핑몰에서도 검색하지 않는다


def test_only_the_first_candidates_are_shown_to_the_picker():
    spring = main_search_spring(*[summary(f"P-3{n:03d}") for n in range(MAX_CANDIDATES_SHOWN + 5)])
    picker = FakePicker([[]])

    run(spring, picker)

    assert MAX_CANDIDATES_SHOWN == 20
    assert picker.asked[0][1] == [f"P-3{n:03d}" for n in range(20)]   # 검색 결과가 많아도 앞에서 20개만 (비용 한도)


def test_candidate_with_table_breaking_id_is_not_counted_toward_the_limit():
    broken = [summary(f"P-4{n}\n") for n in range(5)]
    usable = [summary(f"P-5{n:03d}") for n in range(MAX_CANDIDATES_SHOWN)]
    spring = main_search_spring(*broken, *usable)
    picker = FakePicker([[]])

    run(spring, picker)

    assert picker.asked[0][1] == [f"P-5{n:03d}" for n in range(MAX_CANDIDATES_SHOWN)]


def test_pick_failure_is_logged_without_prompt_or_answer(caplog):
    spring = main_search_spring(summary("P-2001"), products={"P-2001": SAME_MALL})
    picker = LlmCandidatePicker(FakeChatModel(OutputParserException("깨진 JSON: 비밀 응답")))

    with caplog.at_level("WARNING", logger="app.graphs.purchase_item"):
        state = build_item_purchase_graph(spring, picker).invoke(dict(START_INPUT))

    assert state["outcome"] == "NO_PLAN"                              # 선택 실패는 그 쇼핑몰만 넘어간다
    assert "대안 후보 선택 실패 (OutputParserException)" in caplog.text    # 모델 설정 문제를 알 수 있게 오류 종류만
    assert "비밀 응답" not in caplog.text


# ---------- 쇼핑몰(BROWSER) 상품 확인: 202 → 실행기 → 결과 묻기 (#580) ----------


def browser_lookup_graph(polls: list) -> tuple[FakeItemSpring, FakeBrowser, list[float], Any]:
    """지정 상품(P-1001) 조회에 Spring 이 202 토큰(계약 예시)을 주는 그래프. 실행기 · 시계는 가짜다."""
    raw = json.loads((CONTRACTS / "lookup.accepted.response.json").read_text(encoding="utf-8"))
    raw["commandId"] = raw["command"]["commandId"] = COMMAND_ID           # 가짜 실행기 주소에 맞춘다
    spring = FakeItemSpring(tokens={("main", "P-1001"): CommandToken.model_validate(raw)},
                            polls={UUID(COMMAND_ID): polls})
    browser = FakeBrowser(answer_page=lambda path: path == "/goods/P-1001")
    slept: list[float] = []
    clock = {"now": 0.0}

    def sleep(seconds: float) -> None:
        slept.append(seconds)
        clock["now"] += seconds

    lookups = ItemLookups(spring, "http://executor:10000", transport=executor_transport(browser, raw["commandToken"]),
                          sleep=sleep, clock=lambda: clock["now"])
    return spring, browser, slept, build_item_purchase_graph(spring, FakePicker(), lookups=lookups)


def test_browser_designated_lookup_goes_through_the_executor_and_saves():
    spring, browser, slept, graph = browser_lookup_graph([None, COFFEE.model_copy(update={"command_id": UUID(COMMAND_ID)})])

    state = graph.invoke(dict(START_INPUT))

    assert state["outcome"] == "SAVED"
    assert [(r.action.value, r.path) for r in browser.received] == [("open", "/goods/P-1001"), ("finish", None)]
    assert spring.polled == [UUID(COMMAND_ID)] * 2 and slept == [1.0]
    assert [c.product_ref for c in saved_payload(spring).candidates] == ["P-1001"]
    assert spring.calls == [("main", "P-1001")]                       # 쓸 수 있으니 대안을 찾지 않는다


@pytest.mark.parametrize(("designated", "outcome"), [
    (lookup("P-1001", **OUT_OF_STOCK), "OUT_OF_STOCK"),
    (failed("FAILED", "PRODUCT_NOT_FOUND"), "PRODUCT_NOT_FOUND"),
], ids=["out-of-stock", "not-found"])
def test_browser_designated_out_of_stock_or_missing_goes_on_to_search(designated, outcome):
    """202 경로에서도 품절 · 없음은 대안 사유다: 실행기 결과를 받아 주 거래처 검색으로 넘어간다 (200 경로와 같다)."""
    spring, browser, _, graph = browser_lookup_graph([designated.model_copy(update={"command_id": UUID(COMMAND_ID)})])

    state = graph.invoke(dict(START_INPUT))

    assert [(r.action.value, r.path) for r in browser.received] == [("open", "/goods/P-1001"), ("finish", None)]
    assert spring.calls[:2] == [("main", "P-1001"), ("main", f"검색:{KEYWORD}")]        # 대안을 찾으러 검색한다
    assert state["designated"]["outcome"] == outcome


def test_browser_lookup_without_result_stops_the_job_like_a_lookup_error():
    spring, _, _, graph = browser_lookup_graph([])                    # 30초 안에 결과가 오지 않는다

    state = graph.invoke(dict(START_INPUT))

    assert (state["outcome"], state["stop_reason"]) == ("LOOKUP_STOPPED", "LOOKUP_ERROR")
    assert spring.saved == [] and spring.calls == [("main", "P-1001")]   # 품절이 아니므로 대안을 찾지 않는다


# ---------- 멈춤 · 계획 없음 ----------


def test_login_needed_on_designated_stops_without_searching():
    spring = FakeItemSpring(products={"main": {"P-1001": failed("NEEDS_AUTH", "SESSION_EXPIRED")}})

    state = run(spring)

    assert (state["outcome"], state["stop_reason"]) == ("LOOKUP_STOPPED", "SESSION_EXPIRED")
    assert spring.calls == [("main", "P-1001")] and spring.saved == []


def test_partner_search_error_stops_the_job():
    spring = out_of_stock_spring()
    spring._searches["mall-b"][KEYWORD] = search_failed("FAILED", "LOOKUP_ERROR")

    state = run(spring, FakePicker([["P-2001"]]))

    assert (state["outcome"], state["stop_reason"]) == ("LOOKUP_STOPPED", "LOOKUP_ERROR")
    assert spring.saved == []


def test_address_only_designated_product_is_not_replaced_by_search():
    config = {**CONTEXT_JSON["item"]["purchaseConfig"], "productRef": None, "productUrl": "https://mall-a.example.com/p/1"}
    spring = FakeItemSpring(context=context(item={"purchaseConfig": config}))

    state = run(spring)

    assert state["outcome"] == "NO_PLAN" and state["designated"]["outcome"] == "DESIGNATED_URL_ONLY"
    assert spring.calls == []


def test_designated_product_with_unknown_unit_is_not_a_reason_to_search():
    spring = FakeItemSpring(products={"main": {"P-1001": lookup("P-1001", packUnit="box")}})

    state = run(spring)

    assert state["outcome"] == "NO_PLAN" and state["designated"]["outcome"] == "UNIT_UNKNOWN"
    assert spring.calls == [("main", "P-1001")]


def test_failed_validation_is_not_saved():
    spring = FakeItemSpring(products={"main": {"P-1001": COFFEE}}, validations=[["QTY_MISMATCH"]])

    state = run(spring)

    assert state["outcome"] == "VALIDATION_FAILED" and spring.saved == []


def test_whole_plan_issue_is_not_saved():
    spring = FakeItemSpring(products={"main": {"P-1001": COFFEE}}, validations=[{"issues": ["ITEM_NOT_IN_JOB"]}])

    assert run(spring)["outcome"] == "VALIDATION_FAILED"


def test_finished_job_run_again_does_nothing():
    spring = FakeItemSpring(products={"main": {"P-1001": COFFEE}})
    graph = build_item_purchase_graph(spring, FakePicker(), checkpointer=MemorySaver())
    config = {"configurable": {"thread_id": "job-1"}}

    graph.invoke(dict(START_INPUT), config)
    graph.invoke(dict(START_INPUT), config)

    assert len(spring.saved) == 1 and spring.calls == [("main", "P-1001")]


def test_context_example_is_the_fake_default():
    assert FakeItemSpring().get_item_purchase_context(1) == CONTEXT


# ---------- 검증에서 떨어진 뒤 (3c) ----------


def designated_ok_then_alternatives(code: str) -> FakeItemSpring:
    """지정 상품은 조회로는 쓸 수 있지만 Spring 검증에서 code 로 떨어진다. 대안은 out_of_stock_spring 과 같다."""
    spring = out_of_stock_spring(validations=[[code]])
    spring._products["main"]["P-1001"] = COFFEE
    return spring


@pytest.mark.parametrize("code", ["PRICE_LIMIT_EXCEEDED", "ARRIVAL_TOO_LATE"])
def test_designated_failing_price_or_arrival_becomes_reason_to_search(code):
    spring = designated_ok_then_alternatives(code)
    picker = FakePicker([["P-2001", "P-2003"], ["B-3101"]])

    state = run(spring, picker)

    assert state["outcome"] == "SAVED"
    assert len(spring.validated) == 2                                 # 지정 상품 → 대안
    assert picker.asked[0] == ("원두", ["P-2001", "P-2003"])          # 떨어진 지정 상품은 다시 보이지 않는다
    payload = saved_payload(spring)
    assert payload.designated.model_dump() == {"supplierId": 3, "productRef": "P-1001", "outcome": code}
    assert [c.product_ref for c in payload.candidates] == ["B-3101", "P-2001"]
    assert all(c.alternative.reason == code for c in payload.candidates)
    assert spring.saved[0].generation_context["validations"] == 2


def test_designated_failing_other_code_is_not_fixed():
    spring = designated_ok_then_alternatives("QTY_MISMATCH")

    state = run(spring)

    assert state["outcome"] == "VALIDATION_FAILED"
    assert all(not call.startswith("검색:") for _, call in spring.calls) and spring.saved == []


def test_failed_alternative_is_replaced_by_spare_and_validated_again():
    # 1번째 검증: 제휴몰 상품이 도착 늦음 → 빼고 예비(P-2003)로 채운다 → 2번째 검증 통과
    spring = out_of_stock_spring(validations=[["ARRIVAL_TOO_LATE", None]])

    state = run(spring, FakePicker([["P-2001", "P-2003"], ["B-3101"]]))

    assert state["outcome"] == "SAVED"
    assert [[c.product_ref for c in plan.candidates] for plan in spring.validated] == [["B-3101", "P-2001"], ["P-2001", "P-2003"]]
    [saved] = spring.saved
    assert [c["productRef"] for c in saved.payload["candidates"]] == ["P-2001", "P-2003"]
    assert saved.evidence["dropped"] == [{"supplierId": None, "mallKey": "mall-b", "productRef": "B-3101", "code": "ARRIVAL_TOO_LATE"}]
    assert saved.generation_context["validations"] == 2


def test_failed_alternative_without_spare_saves_the_passing_one():
    spring = out_of_stock_spring(validations=[[None, "SUBSTITUTE_NOT_ALLOWED"]])

    state = run(spring, FakePicker([["P-2001"], ["B-3101"]]))        # P-2003 을 고르지 않아 예비가 없다

    assert state["outcome"] == "SAVED" and len(spring.validated) == 1      # 다시 검증하지 않는다
    [saved] = spring.saved
    assert [c["productRef"] for c in saved.payload["candidates"]] == ["B-3101"]
    assert [d["productRef"] for d in saved.evidence["dropped"]] == ["P-2001"]


def test_all_alternatives_failing_without_spares_is_no_plan():
    spring = out_of_stock_spring(validations=[["PRICE_LIMIT_EXCEEDED", "ARRIVAL_TOO_LATE"]])

    state = run(spring, FakePicker([["P-2001"], ["B-3101"]]))

    assert state["outcome"] == "NO_PLAN" and spring.saved == []
    assert [d["code"] for d in state["dropped"]] == ["PRICE_LIMIT_EXCEEDED", "ARRIVAL_TOO_LATE"]


def test_alternative_failing_other_code_is_not_fixed():
    spring = out_of_stock_spring(validations=[["PRODUCT_MISMATCH", None]])

    state = run(spring, FakePicker([["P-2001", "P-2003"], ["B-3101"]]))

    assert state["outcome"] == "VALIDATION_FAILED" and spring.saved == [] and len(spring.validated) == 1


def test_validation_stops_at_the_limit():
    # 지정 상품 가격 초과 → 대안 [B-3101, P-2001] 중 B 도착 늦음 → 예비로 채운 [P-2001, P-2003] 중 P-2001 대체 조건 위반
    # → 3번째 검증이라 더 채우지 않고 통과한 P-2003 만 저장한다
    spring = designated_ok_then_alternatives("PRICE_LIMIT_EXCEEDED")
    spring._validations += [["ARRIVAL_TOO_LATE", None], ["SUBSTITUTE_NOT_ALLOWED", None]]

    state = run(spring, FakePicker([["P-2001", "P-2003"], ["B-3101"]]))

    assert state["outcome"] == "SAVED" and len(spring.validated) == 3
    [saved] = spring.saved
    assert [c["productRef"] for c in saved.payload["candidates"]] == ["P-2003"]
    assert [d["productRef"] for d in saved.evidence["dropped"]] == ["B-3101", "P-2001"]


# ---------- 단골 가게 "대안 탐색" (3d) ----------

MANUAL_INPUT = {**START_INPUT, "alternatives_for": {"suggestionId": 140, "baseVersion": 1}}
MANUAL_SUPPLIER = {"supplierId": 9, "name": "동네상회", "orderChannel": "MANUAL", "leadTimeDays": None}
PARTNERS = [{"mallKey": "mall-b", "name": "○○컬리", "supplierId": None}, {"mallKey": "mall-a", "name": "○○마켓", "supplierId": 3}]


def manual_spring(**changes) -> FakeItemSpring:
    """단골 가게(동네상회) 원두. 제휴몰: ○○컬리(등록 안 함) · ○○마켓(거래처 3으로 등록)."""
    defaults = {
        "context": context(supplier=MANUAL_SUPPLIER, partnerMalls=PARTNERS),
        "products": {"mall-b": {"B-3101": PARTNER}, 3: {"P-2001": SAME_MALL}},
        "searches": {"mall-b": {KEYWORD: search(KEYWORD, summary("B-3101"))}, 3: {KEYWORD: search(KEYWORD, summary("P-2001"))}},
    }
    return FakeItemSpring(**(defaults | changes))


def run_manual(spring: FakeItemSpring, picker: FakePicker) -> dict:
    return build_item_purchase_graph(spring, picker).invoke(dict(MANUAL_INPUT))


def test_manual_alternative_search_finds_partner_candidates_only():
    spring = manual_spring()

    state = run_manual(spring, FakePicker([["B-3101"], ["P-2001"]]))

    assert state["outcome"] == "SAVED"
    # 지정 상품 조회도, 단골 가게 검색도 없다. 제휴몰만 찾는다
    assert spring.calls == [("mall-b", f"검색:{KEYWORD}"), ("mall-b", "B-3101"), (3, f"검색:{KEYWORD}"), (3, "P-2001")]
    payload = saved_payload(spring)
    assert payload.designated.model_dump() == {"supplierId": 9, "productRef": None, "outcome": "MANUAL_SUPPLIER"}
    assert [(c.mall(), c.product_ref) for c in payload.candidates] == [(("mall", "mall-b"), "B-3101"), (("supplier", 3), "P-2001")]
    assert all(c.alternative.model_dump() == {"reason": "OWNER_REQUESTED", "designatedProductRef": None}
               for c in payload.candidates)
    assert "요청하신 대로" in spring.saved[0].summary
    # 화면은 단골 가게 줄(C1)에 "추천"을 붙인다 → 요약은 대안 첫 줄을 "추천"이라 하지 않는다
    assert "대안 중 가장 싼 곳: ○○컬리" in spring.saved[0].summary and "추천:" not in spring.saved[0].summary


def test_manual_search_without_usable_candidate_makes_no_new_version():
    spring = manual_spring()

    state = run_manual(spring, FakePicker([[], []]))

    assert state["outcome"] == "NO_PLAN" and spring.validated == [] and spring.saved == []


def test_manual_search_without_partner_malls_makes_no_new_version():
    spring = manual_spring(context=context(supplier=MANUAL_SUPPLIER, partnerMalls=[]))

    state = run_manual(spring, FakePicker())

    assert state["outcome"] == "NO_PLAN" and spring.calls == []


def test_manual_candidate_failing_validation_is_dropped():
    spring = manual_spring(validations=[["ARRIVAL_TOO_LATE", None]])

    state = run_manual(spring, FakePicker([["B-3101"], ["P-2001"]]))

    assert state["outcome"] == "SAVED"
    [saved] = spring.saved
    assert [c["productRef"] for c in saved.payload["candidates"]] == ["P-2001"]
    assert [d["productRef"] for d in saved.evidence["dropped"]] == ["B-3101"]


def test_manual_supplier_without_alternatives_input_does_nothing():
    # 단골 가게 제안은 Spring 이 만든다. 대안 탐색 입력 없이 단골 가게 품목이 오면 만들지 않는다
    spring = manual_spring()

    state = run(spring)

    assert state["outcome"] == "NO_PLAN" and spring.calls == []


# ---------- 쇼핑몰 주 거래처 "대안 추천 받기" (지정 상품 OK 인 추천에서 사장님이 요청) ----------


def online_alternative_spring(**changes) -> FakeItemSpring:
    """주 거래처 ○○마켓(지정 P-1001, 쓸 수 있음) + 제휴몰 ○○컬리. 주 거래처 검색 결과에 지정 상품도 있다."""
    defaults = {
        "products": {"main": {"P-1001": COFFEE, "P-2001": SAME_MALL}, "mall-b": {"B-3101": PARTNER}},
        "searches": {
            "main": {KEYWORD: search(KEYWORD, summary("P-1001"), summary("P-2001"))},
            "mall-b": {KEYWORD: search(KEYWORD, summary("B-3101"))},
        },
    }
    return FakeItemSpring(**(defaults | changes))


def test_online_alternative_search_finds_main_and_partner_candidates():
    spring = online_alternative_spring()

    state = run_manual(spring, FakePicker([["P-2001"], ["B-3101"]]))

    assert state["outcome"] == "SAVED"
    # 지정 상품은 다시 조회하지 않는다 (기준 추천에 이미 있다). 주 거래처 · 제휴몰을 모두 찾는다
    assert spring.calls == [("main", f"검색:{KEYWORD}"), ("main", "P-2001"), ("mall-b", f"검색:{KEYWORD}"), ("mall-b", "B-3101")]
    payload = saved_payload(spring)
    supplier_id = CONTEXT.supplier.supplier_id
    assert payload.designated.model_dump() == {"supplierId": supplier_id, "productRef": "P-1001", "outcome": "OK"}
    assert [(c.mall(), c.product_ref) for c in payload.candidates] == [(("mall", "mall-b"), "B-3101"), (("supplier", supplier_id), "P-2001")]
    assert all(c.alternative.model_dump() == {"reason": "OWNER_REQUESTED", "designatedProductRef": "P-1001"}
               for c in payload.candidates)
    [saved] = spring.saved
    assert saved.summary.startswith("요청하신 대로 대신 살 다른 상품 2개를 찾았어요")
    # 화면은 주 거래처 줄(C1)에 "추천"을 붙인다 → 요약은 대안 첫 줄을 "추천"이라 하지 않는다
    assert "대안 중 가장 싼 곳: ○○컬리 (배송비 포함)" in saved.summary and "추천:" not in saved.summary


def test_online_alternative_search_skips_designated_product_in_main_mall():
    spring = online_alternative_spring()
    picker = FakePicker([["P-2001"], ["B-3101"]])

    run_manual(spring, picker)

    main_found = picker.asked[0][1]
    assert "P-1001" not in main_found and "P-2001" in main_found


def test_online_alternative_candidate_failing_validation_is_dropped_not_researched():
    spring = online_alternative_spring(validations=[["PRICE_LIMIT_EXCEEDED", None]])

    state = run_manual(spring, FakePicker([["P-2001"], ["B-3101"]]))

    assert state["outcome"] == "SAVED"
    assert len(spring.validated) == 1                                  # 지정 상품 재탐색으로 가지 않는다
    assert spring.calls.count(("main", f"검색:{KEYWORD}")) == 1
    [saved] = spring.saved
    assert [c["productRef"] for c in saved.payload["candidates"]] == ["P-2001"]
    assert [d["productRef"] for d in saved.evidence["dropped"]] == ["B-3101"]


def test_online_alternative_search_without_designated_product_does_nothing():
    spring = online_alternative_spring(context=context(item={"purchaseConfig": None}))

    state = run_manual(spring, FakePicker())

    assert state["outcome"] == "NO_PLAN" and spring.calls == []
