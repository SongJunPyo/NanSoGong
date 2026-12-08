"""신메뉴 추천 품질 평가 (#472): 입력 · 시작 요청 · 실행 흐름. 가짜 Spring 만 쓴다 (실제 Spring · 모델 · LangSmith 없음).
결과 요약 · 실패 사유는 레시피 초안과 같다 (test_evals_recipe.py)."""

import pytest

from app.models.recipe import NewMenuJobInput
from evals.new_menu import EXAMPLES, make_target, start_body
from scripts.check_traces import find_leaks
from tests.live_eval_fakes import FakeDb, FakeSpring, no_wait

BY_NAME = {example["name"]: example for example in EXAMPLES}
ITEMS = [
    {"id": 1, "name": "우유", "active": True, "itemType": "INGREDIENT"},
    {"id": 2, "name": "원두", "active": True, "itemType": "INGREDIENT"},
    {"id": 3, "name": "버터", "active": True, "itemType": "INGREDIENT"},
    {"id": 4, "name": "계란", "active": True, "itemType": "INGREDIENT"},
    {"id": 5, "name": "컵", "active": True, "itemType": "PACKAGING"},           # 원재료가 아니면 고르지 않는다
    {"id": 6, "name": "계란", "active": False, "itemType": "INGREDIENT"},       # 사용 중지
]
ACTIVE_INGREDIENTS = [item for item in ITEMS if item["active"] and item["itemType"] == "INGREDIENT"]


def test_examples_have_unique_names():
    assert len(BY_NAME) == len(EXAMPLES)


@pytest.mark.parametrize("name", BY_NAME)
def test_example_becomes_a_job_input_with_nothing_to_hide(name):
    example = BY_NAME[name]
    body = start_body(example["request"], ACTIVE_INGREDIENTS)

    NewMenuJobInput.model_validate(body)        # Spring 이 그대로 넘기는 칸 (방향 · 종류 · 재료 번호 · 키워드 · 조건)
    assert list(find_leaks(example)) == []


def test_start_body_turns_ingredient_names_into_ids():
    assert start_body(BY_NAME["stock-food-butter-egg"]["request"], ACTIVE_INGREDIENTS) == \
        {"direction": "STOCK", "menuGroup": "FOOD", "itemIds": [3, 4]}
    assert start_body({"focus": "달지 않게"}, ACTIVE_INGREDIENTS) == {"focus": "달지 않게"}


def test_target_uses_only_active_ingredients():
    spring = FakeSpring({"suggestion": {"status": "PENDING"}}, items=ITEMS)
    outputs = make_target(spring, FakeDb(), 60, no_wait)(BY_NAME["stock-food-butter-egg"])

    assert spring.posts == [("/menus/new-menu-suggestions", {"direction": "STOCK", "menuGroup": "FOOD", "itemIds": [3, 4]})]
    assert outputs["result"]["passed"] is True


def test_target_unknown_ingredient_raises():
    spring = FakeSpring(items=[item for item in ITEMS if item["name"] != "우유"])
    with pytest.raises(RuntimeError, match="우유"):
        make_target(spring, FakeDb(), 60, no_wait)(BY_NAME["stock-drink-milk"])
