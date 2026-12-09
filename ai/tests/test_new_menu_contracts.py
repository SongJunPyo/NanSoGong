"""Spring 과 같은 예시 JSON 으로 신메뉴 추천 계약을 확인한다 (#132 · #133).

예시는 저장소 맨 위 contracts/new-menu/ 에 있고, Java NewMenuContractTest 도 같은 파일을 읽는다.
- job.input.json          Spring → Python POST /jobs 의 input
- context.response.json   GET .../menu-suggest-context 응답
- trends.*.json           POST .../trends 요청 · 응답 (조회됨 · 조회 못 함)
- suggestion.request.json POST .../suggestions 요청 (신메뉴의 payload · evidence 모양)
"""

import json
from pathlib import Path

import pytest

from app.graphs.recipe import new_menu_evidence
from app.models.new_menu import (
    MenuSuggestContext,
    NewMenuDraft,
    SalesMenu,
    SalesSummary,
    SuggestCategory,
    SuggestItem,
    SuggestMenu,
    TrendRequest,
    TrendResult,
)
from app.models.recipe import NewMenuJobInput, RecipeValidation
from app.models.suggestion import SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "new-menu"

# Java 가 더 주지만 Python 이 일부러 받지 않는 칸 (app/models/new_menu.py · recipe.py 설명 참고)
IGNORED_ITEM_FIELDS = {"costSource"}
IGNORED_MENU_FIELDS = {"price", "recipe"}


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록. 저장하지 않는 칸(exclude, 예: 신메뉴 selectedItemsFit)은 뺀다."""
    return {field.alias or name for name, field in model.model_fields.items() if not field.exclude}


def test_job_input_has_same_fields_as_python_model():
    example = load("job.input.json")

    job_input = NewMenuJobInput.model_validate(example)

    assert set(example) == json_names(NewMenuJobInput)
    assert job_input.focus == example["focus"]
    assert (job_input.direction, job_input.menu_group, job_input.item_ids) == ("STOCK", "DRINK", [12, 15])
    # 접수는 정리한 입력으로 저장 · 비교한다. 값이 없는 칸은 빠진다 (이전 방식 입력은 예전 모양 그대로)
    assert job_input.model_dump(mode="json") == {k: v for k, v in example.items() if v is not None}
    assert NewMenuJobInput.model_validate({"focus": "겨울 음료"}).model_dump(mode="json") == {"focus": "겨울 음료"}


def test_context_response_fields_are_all_known_to_python():
    example = load("context.response.json")

    context = MenuSuggestContext.model_validate(example)

    # Python 이 모르는 칸 이름은 조용히 버려지므로, 일부러 안 받는 칸 말고는 모두 모델에 있어야 한다
    assert set(example) <= json_names(MenuSuggestContext)
    for item in example["items"]:
        assert set(item) - IGNORED_ITEM_FIELDS <= json_names(SuggestItem)
    for menu in example["menus"]:
        assert set(menu) - IGNORED_MENU_FIELDS <= json_names(SuggestMenu)
    assert set(example["sales"]) <= json_names(SalesSummary)
    for sales_menu in example["sales"]["popular"] + example["sales"]["poor"]:
        assert set(sales_menu) <= json_names(SalesMenu)
    for category in example["categories"]:
        assert set(category) == json_names(SuggestCategory)
    # 판매 중지 메뉴도 읽는다 (같은 이름을 다시 추천하지 않게)
    assert [m.sale_status for m in context.menus] == ["ON_SALE", "INACTIVE"]
    assert [(c.name, c.group) for c in context.categories] == [("커피", "DRINK"), ("음료", "DRINK"), ("디저트", "FOOD")]


def test_context_without_categories_is_readable():
    # 이 칸을 넣기 전의 Spring 응답 · 체크포인트도 읽는다
    example = {k: v for k, v in load("context.response.json").items() if k != "categories"}

    assert MenuSuggestContext.model_validate(example).categories == []


def test_sales_and_data_gaps_go_back_out_unchanged():
    # 근거(evidence.sales · dataGaps)로 받은 값 그대로 다시 보낸다. 숫자가 문자열로 바뀌거나 칸이 빠지면 안 된다
    example = load("context.response.json")

    sent = MenuSuggestContext.model_validate(example).model_dump(mode="json")

    assert sent["sales"] == example["sales"]
    assert sent["dataGaps"] == example["dataGaps"]


def test_context_without_sales_is_readable():
    # 판매를 하루도 받지 못하면 sales 자체가 null 로 온다 (SALES_NOT_RECEIVED)
    example = {**load("context.response.json"), "sales": None, "dataGaps": ["SALES_NOT_RECEIVED"]}

    assert MenuSuggestContext.model_validate(example).sales is None


# ---------- 트렌드 · 제안 저장 ----------


def test_trend_request_has_same_fields_as_python_model():
    example = load("trends.request.json")

    assert TrendRequest.model_validate(example).model_dump(mode="json") == example


@pytest.mark.parametrize("name", ["trends.response.json", "trends.unavailable.response.json"])
def test_trend_response_goes_back_out_unchanged(name):
    # 근거(evidence.trends)로 받은 응답 그대로 다시 보낸다
    example = load(name)

    trends = TrendResult.model_validate(example)

    assert trends.model_dump(mode="json") == example
    assert trends.available is (name == "trends.response.json")


def test_suggestion_payload_has_same_fields_as_python_candidate():
    example = load("suggestion.request.json")
    # keywords 는 LLM 후보 칸이 아니라 추천 전에 조회한 검색어를 저장할 때 코드가 붙인다 (#182)
    drafted = {k: v for k, v in example["payload"].items() if k != "keywords"}

    candidate = NewMenuDraft.model_validate(drafted)

    assert set(example["payload"]) == json_names(NewMenuDraft) | {"keywords"}
    assert candidate.model_dump(mode="json") == drafted
    # Python 이 실제로 보내는 칸과 같아야 한다 (status 는 쿠폰 보류에서만 보내므로 신메뉴 요청에는 없다)
    assert set(SuggestionSave.model_validate(example).model_dump(mode="json")) == set(example)


def test_python_builds_the_same_evidence_as_the_example():
    # 예시의 payload · 검증 결과 · 맥락을 그래프 상태(실제와 같이 모델을 거친 모양)로 넣으면,
    # Python 이 더하는 근거 칸이 예시의 evidence 와 같아야 한다
    example = load("suggestion.request.json")
    evidence = example["evidence"]
    validation = RecipeValidation.model_validate(evidence).model_dump(mode="json")
    context = {**load("context.response.json"), "sales": evidence["sales"]}
    state = {
        "draft": NewMenuDraft.model_validate(example["payload"]).model_dump(mode="json"),
        "validation": validation, "context": MenuSuggestContext.model_validate(context).model_dump(mode="json"),
        "trends": evidence["trends"], "base_date": evidence["baseDate"], "focus": evidence["focus"],
        "direction": evidence["direction"], "menu_group": evidence["menuGroup"], "item_ids": None, "keyword": evidence["keyword"],
    }

    added = new_menu_evidence(state)

    assert added == {key: evidence[key] for key in added}
    assert set(evidence) == set(validation) | set(added)        # 검증 결과 칸 + 더한 칸 말고 다른 칸은 없다
    # 고른 키워드는 조회한 검색어의 맨 앞이다 (#481)
    assert example["payload"]["keywords"][0] == evidence["keyword"]


def test_selected_items_evidence_takes_names_from_context():
    # 남은 재료 방향: 고른 재료 번호를 맥락의 이름과 함께 적는다. 맥락에 없는 번호(시작 뒤 사용 중지 등)는 이름이 null
    example = load("suggestion.request.json")
    context = MenuSuggestContext.model_validate(load("context.response.json")).model_dump(mode="json")
    state = {
        "draft": NewMenuDraft.model_validate(example["payload"]).model_dump(mode="json"),
        "validation": RecipeValidation.model_validate(example["evidence"]).model_dump(mode="json"), "context": context,
        "direction": "STOCK", "menu_group": "DRINK", "item_ids": [2, 99],
    }

    added = new_menu_evidence(state)

    assert added["selectedItems"] == [{"itemId": 2, "itemName": "우유"}, {"itemId": 99, "itemName": None}]
    assert (added["direction"], added["menuGroup"], added["keyword"]) == ("STOCK", "DRINK", None)
