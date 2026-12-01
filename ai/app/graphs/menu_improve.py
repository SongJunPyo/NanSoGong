"""메뉴 개선 추천 (#137, 작업 MENU_IMPROVE_SUGGEST). docs/rules/ai.md 메뉴 개선 추천, contracts/menu-improve/README.md.

이 파일에는 LLM 에 보낼 글 만들기와 LLM 호출만 있다. 그래프(맥락 조회 → 생성 → 이름 검사 → 저장)는 아래에 이어 붙인다.

- 숫자는 Spring 이 계산한 값을 옮겨 적기만 한다. 단가 상승률 같은 새 숫자를 코드도 LLM 도 만들지 않는다.
- 판매가 금액은 LLM 에 보내지 않는다 (글에 판매가를 쓰지 않게. 화면이 참고 판매가를 따로 보여 준다).
  지금 / 비교 시점 판매가가 다르면 "바뀜" 이라는 사실만 알린다.
- 판매량 · 매출은 맥락에 없고 보내지도 않는다 (판매 부진은 쿠폰 추천이 다룬다).
- 모르는 값은 0 이 아니라 "모름" · "비교 자료 없음" 으로 적는다 (LLM 이 짐작하지 않게).
"""

from typing import Protocol

from langchain_core.exceptions import ModelRefusalError, OutputParserException
from langchain_core.language_models import BaseChatModel

from app.models.menu_improve import Amount, MenuImproveContext, MenuImproveDraft, MenuImproveLine
from app.prompts import render

NO_COMPARISON = "비교 자료 없음"
UNIT_LABELS = {"G": "g", "ML": "ml", "EA": "개"}
COST_GROUP_LABELS = {"DRINK": "음료 (우유 없음)", "MILK_DRINK": "우유 든 음료", "DESSERT": "디저트 · 푸드"}
REASON_LABELS = {
    "COST_RATE_OVER_TARGET": "지금 원가율이 목표 원가율보다 높음",
    "PROFIT_DROPPED": "1개당 이익이 비교 시점보다 10% 이상 줄어듦",
}


class ImproveGenerationError(Exception):
    """LLM 이 형식에 맞는 추천을 돌려주지 않았다 (모델 검사 실패 · 응답 없음 · 거절)."""


class ImproveWriter(Protocol):
    """개선 추천을 쓰는 쪽. 실제로는 LLM, 테스트에서는 정해진 추천을 돌려주는 가짜.

    rejected_name: 앞에서 제안했다가 기존 이름과 겹친 새 이름. 있으면 다른 이름으로 다시 쓰게 한다.
    """

    def write(self, context: MenuImproveContext, rejected_name: str | None = None) -> MenuImproveDraft: ...


def _num(value: Amount) -> str:
    """받은 숫자를 읽기 좋게 적는다 (계산하지 않는다). 1370.0 → 1,370 · 2.5 → 2.5"""
    if isinstance(value, float) and value.is_integer():
        value = int(value)
    if isinstance(value, int):
        return f"{value:,}"
    return f"{value:,.4f}".rstrip("0").rstrip(".")


def _won(amount: Amount | None, missing: str = NO_COMPARISON) -> str:
    return missing if amount is None else f"{_num(amount)}원"


def _rate(rate: Amount) -> str:
    return f"{_num(rate)}%"


def _unit_cost(cost: Amount | None, unit: str) -> str:
    return "모름" if cost is None else f"1{UNIT_LABELS[unit]}당 {_num(cost)}원"


def _line(line: MenuImproveLine) -> str:
    change = ""
    if line.unit_cost is not None and line.previous_unit_cost is not None:
        if line.unit_cost > line.previous_unit_cost:
            change = " (오름)"
        elif line.unit_cost < line.previous_unit_cost:
            change = " (내림)"
        else:
            change = " (같음)"
    return (
        f"{line.item_name} | {_num(line.quantity)}{UNIT_LABELS[line.unit]} | "
        f"{_unit_cost(line.previous_unit_cost, line.unit)} → {_unit_cost(line.unit_cost, line.unit)}{change}"
    )


def _profit_change(context: MenuImproveContext) -> str:
    target = context.target
    if target.profit_change_rate is not None:
        return _rate(target.profit_change_rate)
    if target.previous_gross_profit is None:
        return NO_COMPARISON
    return "계산할 수 없음 (비교 시점 이익이 0원 이하)"


def build_prompt(context: MenuImproveContext, rejected_name: str | None = None) -> str:
    """LLM 에 보낼 글. 판매가 금액은 넣지 않는다."""
    target = context.target
    price_changed = target.previous_price is not None and target.previous_price != target.price
    target_rate = _rate(target.target_cost_rate)
    if target.target_cost_rate_default:
        target_rate += " (매장이 정하지 않아 기본값)"
    reasons = "\n".join(f"- {REASON_LABELS[code]}" for code in target.reasons if code in REASON_LABELS) or "(없음)"
    menu_names = ", ".join(dict.fromkeys(context.menu_names)) or "(없음)"     # 같은 이름은 한 번만
    feedback = render("menu-improve-rename", rejected_name=rejected_name) if rejected_name else ""
    return render(
        "menu-improve",
        feedback=feedback,
        base_date=context.base_date.isoformat(),
        compared_date=context.compared_date.isoformat(),
        menu_name=target.name,
        category=target.category or "분류 없음",
        cost_group=COST_GROUP_LABELS.get(target.cost_group, "그룹 없음 (매장 기본 목표 원가율)"),
        price_note="- 판매가: 비교 시점 뒤에 바뀜\n" if price_changed else "",
        cost=_won(target.cost),
        cost_rate=_rate(target.cost_rate),
        target_cost_rate=target_rate,
        gross_profit=_won(target.gross_profit),
        previous_cost=_won(target.previous_cost),
        previous_gross_profit=_won(target.previous_gross_profit),
        profit_change_rate=_profit_change(context),
        reasons=reasons,
        lines="\n".join(_line(line) for line in context.lines) or "(없음)",
        menu_names=menu_names,
    )


class LlmImproveWriter:
    """LLM 구조화 출력으로 MenuImproveDraft 를 받는다. 테스트에서는 쓰지 않는다 (실제 모델 = 과금).

    쿠폰 LlmConditionWriter 와 같은 방식: 형식 오류 · 모델 거절만 ImproveGenerationError 로 바꾸고,
    네트워크 · API 오류는 그대로 올려서 작업 실행기가 재시도한다. format_errors 는 회사 SDK 별 형식 실패 오류다.
    """

    def __init__(self, chat_model: BaseChatModel, format_errors: tuple[type[Exception], ...] = ()):
        self._structured = chat_model.with_structured_output(MenuImproveDraft, method="json_schema")
        # ValueError: 구조화 출력 파서가 결과를 못 찾을 때 (ValidationError · OutputParserException 도 ValueError 다)
        self._format_errors = (ValueError, OutputParserException, ModelRefusalError, *format_errors)

    def write(self, context: MenuImproveContext, rejected_name: str | None = None) -> MenuImproveDraft:
        prompt = build_prompt(context, rejected_name)     # 프롬프트 파일 오류가 형식 오류로 숨지 않게 try 밖에서 만든다
        try:
            draft = self._structured.invoke(prompt)
        except self._format_errors as exc:
            raise ImproveGenerationError("모델 출력이 개선 추천 형식에 맞지 않습니다") from exc
        if draft is None:
            raise ImproveGenerationError("모델이 개선 추천을 돌려주지 않았습니다")
        return draft
