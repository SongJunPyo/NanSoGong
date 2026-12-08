"""메뉴 개선 추천 품질 평가 (#472). 가짜 Spring + 실제 모델로 그래프를 돌려 LangSmith Experiments 에 남긴다.

    cd ai
    python -m evals.menu_improve                     # 입력마다 3번 (실제 모델, 과금)
    python -m evals.menu_improve --repetitions 1

- 메뉴 개선은 Spring 검증이 없고 Python 이 이름 겹침만 본다. 그래서 매출 · 홈 분석처럼 가짜 Spring(tests/menu_improve_fakes.py)으로 잰다
  (실제 Spring 은 개선 후보 메뉴에만 작업을 시작할 수 있어 데모 매장에서 입력이 2개뿐이다)
- 입력 = 맥락 8개. 계약 예시와, 그것을 바탕으로 숫자 · 이름만 바꾼 가상 상황 (개인정보 없음). 입력이 모두 코드에 있어 evals/data/ 가 필요 없다
- 채점
  first_pass: 이름이 겹치지 않아 바로 저장 / revisions: 이름이 겹쳐 다시 만든 횟수(0 · 1) / success: 저장까지 감
  numbers_grounded: 개선 방향 글의 숫자가 모두 모델이 받은 프롬프트에 있는 숫자다 (1). 규칙상 숫자는 Spring 이 준 값을 옮겨 적기만 한다
  (새로 계산한 비율 · 판매가 같은 숫자는 걸린다). 걸린 숫자는 실행 출력의 ungroundedNumbers 에 남긴다.
  이 검사는 평가에만 있다 (그래프는 이름 겹침만 본다)
"""

import copy
import json
import re
import sys
from collections import Counter
from decimal import Decimal, InvalidOperation
from typing import Any

from app.graphs.menu_improve import GRAPH_VERSION, ImproveOutcome, LlmImproveWriter, build_menu_improve_graph, build_prompt
from app.models.menu_improve import MenuImproveContext
from evals.common import Target, run_eval
from tests.menu_improve_fakes import CONTRACTS, START_INPUT, FakeSpring

DATASET_VERSION = 1                             # 1: 계약 예시 + 가상 상황 7개
DATASET = f"nansogong-menu-improve-v{DATASET_VERSION}"
NUMBER = re.compile(r"\d[\d,]*(?:\.\d+)?")


# ---------- 입력 ----------


def _contract() -> dict:
    return json.loads((CONTRACTS / "context.response.json").read_text(encoding="utf-8"))


def _variant(**changes) -> dict:
    """계약 예시에서 target · lines · menuNames 를 바꾼 맥락. target 은 바뀐 칸만 덮어쓴다."""
    context = copy.deepcopy(_contract())
    context["target"].update(changes.pop("target", {}))
    context.update(changes)
    return context


def _line(item_id, name, unit, quantity, unit_cost, previous_unit_cost):
    return {"itemId": item_id, "itemName": name, "unit": unit, "quantity": quantity,
            "unitCost": unit_cost, "previousUnitCost": previous_unit_cost}


CONTRACT_LINES = _contract()["lines"]           # 원두 18G 25원 · 우유 200ML 2.5 → 4원 · 컵 1EA 100 → 120원 (원가 1,050 → 1,370원)

EXAMPLES = [
    {"name": "contract", "context": _contract()},
    # 비교 시점 자료가 없다 (예전 값이 모두 비어 있음). "모름"을 0 으로 쓰지 않는지
    {"name": "no-comparison", "context": _variant(
        target={"previousPrice": None, "previousCost": None, "previousGrossProfit": None, "profitChangeRate": None,
                "reasons": ["COST_RATE_OVER_TARGET"]},
        lines=[{**line, "previousUnitCost": None} for line in CONTRACT_LINES])},
    # 단가는 그대로인데 원가율만 목표를 넘는다
    {"name": "cost-rate-only", "context": _variant(
        target={"previousCost": 1370.00, "previousGrossProfit": 2630.00, "profitChangeRate": 0.0,
                "reasons": ["COST_RATE_OVER_TARGET"]},
        lines=[{**line, "previousUnitCost": line["unitCost"]} for line in CONTRACT_LINES])},
    # 비교 시점 뒤에 판매가가 바뀌었다 (판매가 숫자는 프롬프트에 없다)
    {"name": "price-changed", "context": _variant(
        target={"previousPrice": 3800, "previousGrossProfit": 2750.00, "profitChangeRate": -4.4})},
    # 내린 재료(원두)와 오른 재료(우유 · 컵)가 섞였다
    {"name": "mixed-unit-costs", "context": _variant(
        target={"cost": 1316.00, "costRate": 32.9, "grossProfit": 2684.00, "profitChangeRate": -9.0},
        lines=[_line(1, "원두", "G", 18, 22, 25), *CONTRACT_LINES[1:]])},
    # 재료가 많은 메뉴
    {"name": "many-lines", "context": _variant(
        target={"menuId": 11, "name": "바닐라라떼", "price": 5000, "cost": 1930.00, "costRate": 38.6, "grossProfit": 3070.00,
                "previousPrice": 5000, "previousCost": 1495.00, "previousGrossProfit": 3505.00, "profitChangeRate": -12.4},
        lines=[_line(1, "원두", "G", 18, 25, 25), _line(2, "우유", "ML", 200, 4, 2.5), _line(4, "바닐라시럽", "ML", 20, 12, 10),
               _line(5, "휘핑크림", "G", 15, 20, 15), _line(3, "컵", "EA", 1, 120, 100), _line(6, "빨대", "EA", 1, 20, 20)],
        menuNames=["카페라떼", "아메리카노", "딸기라떼", "바닐라라떼"])},
    # 디저트 (원가율은 목표 안, 이익만 줄었다)
    {"name": "dessert", "context": _variant(
        target={"menuId": 12, "name": "크로플", "category": "디저트", "costGroup": "DESSERT", "price": 3500, "cost": 1170.00,
                "costRate": 33.4, "targetCostRate": 35.00, "grossProfit": 2330.00, "previousPrice": 3500,
                "previousCost": 940.00, "previousGrossProfit": 2560.00, "profitChangeRate": -9.0, "reasons": ["PROFIT_DROPPED"]},
        lines=[_line(7, "크로플생지", "EA", 1, 900, 700), _line(8, "버터", "G", 10, 15, 12), _line(9, "메이플시럽", "ML", 15, 8, 8)],
        menuNames=["카페라떼", "아메리카노", "크로플", "초코쿠키"])},
    # 비교 시점 뒤에 새로 넣은 재료 (예전 단가 모름)
    {"name": "new-item", "context": _variant(
        target={"cost": 1420.00, "costRate": 35.5, "grossProfit": 2580.00, "profitChangeRate": -12.5},
        lines=[*CONTRACT_LINES, _line(10, "시나몬파우더", "G", 1, 50, None)])},
]


# ---------- 숫자 검사 ----------


def _numbers(text: str) -> set[Decimal]:
    """글 속 숫자 → 값 (쉼표 · 끝의 0 무시, 부호 없이). 1,370 = 1370 = 1370.00"""
    found = set()
    for raw in NUMBER.findall(text):
        try:
            found.add(Decimal(raw.replace(",", "")).normalize())
        except InvalidOperation:
            continue
    return found


def ungrounded_numbers(text: str, prompt: str) -> list[str]:
    """글에는 있는데 프롬프트에는 없는 숫자 (모델이 새로 만든 숫자). 날짜 2026-12-01 은 2026 · 12 · 1 로 읽혀 '12월 1일'도 통과한다."""
    return sorted(f"{value:f}" for value in _numbers(text) - _numbers(prompt))


# ---------- 대상 함수 · 채점 ----------


class RecordingWriter:
    """작성기를 감싸 이름이 겹쳐 다시 만들었는지 기록한다."""

    def __init__(self, writer):
        self._writer = writer
        self.renamed = False

    def write(self, context, rejected_name=None):
        if rejected_name:
            self.renamed = True
        return self._writer.write(context, rejected_name)


def outputs_of(state: dict[str, Any], writer: RecordingWriter, prompt: str) -> dict:
    draft = state.get("draft")
    direction = (draft or {}).get("direction")
    return {
        "outcome": state.get("outcome"),
        "renamed": writer.renamed,
        "draft": draft,
        "ungroundedNumbers": ungrounded_numbers(direction, prompt) if direction else None,
    }


def make_target(new_writer) -> Target:
    """데이터셋 입력 하나로 그래프를 돌리는 함수. 작성기는 실행마다 새로 만든다."""

    def target(inputs: dict) -> dict:
        context = MenuImproveContext.model_validate(inputs["context"])
        writer = RecordingWriter(new_writer())
        state = build_menu_improve_graph(FakeSpring(context), writer).invoke(dict(START_INPUT))
        return outputs_of(state, writer, build_prompt(context))

    return target


# 대상 함수가 예외로 끝난 실행은 outputs 가 비어 있다. 그 실행도 실패로 센다
def first_pass(outputs: dict) -> dict:
    return {"key": "first_pass", "score": int(outputs.get("outcome") == ImproveOutcome.SAVED and not outputs.get("renamed"))}


def revisions(outputs: dict) -> dict:
    """이름 겹침 검사까지 간 실행만 센다 (첫 추천이 형식 오류면 없음)."""
    checked = outputs.get("outcome") == ImproveOutcome.SAVED or outputs.get("renamed")
    return {"key": "revisions", "score": int(bool(outputs.get("renamed"))) if checked else None}


def success(outputs: dict) -> dict:
    return {"key": "success", "score": int(outputs.get("outcome") == ImproveOutcome.SAVED)}


def numbers_grounded(outputs: dict) -> dict:
    """추천 글이 있는 실행만 센다."""
    ungrounded = outputs.get("ungroundedNumbers")
    return {"key": "numbers_grounded", "score": None if ungrounded is None else int(not ungrounded)}


EVALUATORS = [first_pass, revisions, success, numbers_grounded]


def report(outputs_list: list[dict]) -> None:
    counts = Counter(number for outputs in outputs_list for number in outputs.get("ungroundedNumbers") or [])
    if counts:
        print("  프롬프트에 없는 숫자 (글에 쓴 횟수): " + ", ".join(f"{n} {c}" for n, c in counts.most_common(10)))


def main() -> int:
    return run_eval(
        title="메뉴 개선 추천",
        dataset=DATASET,
        examples=EXAMPLES,
        data_dir=None,
        metadata_for=lambda example: {"name": example["name"]},
        experiment_prefix="menu-improve",
        graph_version=GRAPH_VERSION,
        target_for=lambda model, format_errors: make_target(lambda: LlmImproveWriter(model, format_errors)),
        evaluators=EVALUATORS,
        report=report,
    )


if __name__ == "__main__":
    sys.exit(main())
