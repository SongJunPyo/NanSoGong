"""Spring 과 같은 예시 JSON 으로 신메뉴 추천 계약을 확인한다 (#132 · #133).

예시는 저장소 맨 위 contracts/new-menu/ 에 있고, Java NewMenuContractTest 도 같은 파일을 읽는다.
- job.input.json          Spring → Python POST /jobs 의 input
- context.response.json   GET .../menu-suggest-context 응답
"""

import json
from pathlib import Path

from app.models.new_menu import MenuSuggestContext, SalesMenu, SalesSummary, SuggestMenu
from app.models.recipe import ContextItem, NewMenuJobInput

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "new-menu"

# Java 가 더 주지만 Python 이 일부러 받지 않는 칸 (app/models/new_menu.py · recipe.py 설명 참고)
IGNORED_ITEM_FIELDS = {"costSource"}
IGNORED_MENU_FIELDS = {"price", "recipe"}


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def json_names(model) -> set[str]:
    """모델 칸의 JSON 이름(camelCase) 목록."""
    return {field.alias or name for name, field in model.model_fields.items()}


def test_job_input_has_same_fields_as_python_model():
    example = load("job.input.json")

    job_input = NewMenuJobInput.model_validate(example)

    assert set(example) == json_names(NewMenuJobInput)
    assert job_input.focus == example["focus"]


def test_context_response_fields_are_all_known_to_python():
    example = load("context.response.json")

    context = MenuSuggestContext.model_validate(example)

    # Python 이 모르는 칸 이름은 조용히 버려지므로, 일부러 안 받는 칸 말고는 모두 모델에 있어야 한다
    assert set(example) <= json_names(MenuSuggestContext)
    for item in example["items"]:
        assert set(item) - IGNORED_ITEM_FIELDS <= json_names(ContextItem)
    for menu in example["menus"]:
        assert set(menu) - IGNORED_MENU_FIELDS <= json_names(SuggestMenu)
    assert set(example["sales"]) <= json_names(SalesSummary)
    for sales_menu in example["sales"]["popular"] + example["sales"]["poor"]:
        assert set(sales_menu) <= json_names(SalesMenu)
    # 판매 중지 메뉴도 읽는다 (같은 이름을 다시 추천하지 않게)
    assert [m.sale_status for m in context.menus] == ["ON_SALE", "INACTIVE"]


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
