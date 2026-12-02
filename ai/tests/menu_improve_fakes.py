"""메뉴 개선 추천 테스트용 가짜 Spring · 가짜 작성기와 계약 예시 값. 네트워크 · 과금 없이 그래프를 돌린다.

가짜 Spring 은 계약 예시(contracts/menu-improve/)를 그대로 돌려준다.
"""

import json
from pathlib import Path

from app.graphs.menu_improve import build_menu_improve_graph
from app.models.job import JobReport
from app.models.menu_improve import MenuImproveContext, MenuImproveDraft
from app.models.suggestion import SavedSuggestion, SuggestionSave

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "menu-improve"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


CONTEXT = MenuImproveContext.model_validate(load("context.response.json"))   # 메뉴 10 카페라떼
DRAFT = MenuImproveDraft.model_validate(
    {key: value for key, value in load("suggestion.request.json")["payload"].items() if key != "menuId"}
)
START_INPUT = {"job_id": 1, "workflow_key": "menu-improve:menu:10", "menu_id": 10}


def draft_named(name: str | None) -> MenuImproveDraft:
    return DRAFT.model_copy(update={"suggested_name": name})


class FakeSpring:
    """맥락을 돌려주고 받은 저장 요청 · 진행 보고를 기록한다. context 에 예외를 넣으면 맥락 조회 때 던진다."""

    def __init__(self, context: MenuImproveContext | Exception = CONTEXT):
        self._context = context
        self.context_calls = 0
        self.saved: list[SuggestionSave] = []
        self.reports: list[tuple[int, JobReport]] = []      # 워커 테스트용 진행 보고 기록

    def get_menu_improve_context(self, job_id: int) -> MenuImproveContext:
        self.context_calls += 1
        if isinstance(self._context, Exception):
            raise self._context
        return self._context

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        self.saved.append(suggestion)
        return SavedSuggestion(suggestion_id=500, version=1)

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))


class FakeWriter:
    """drafts 에 넣은 추천을 차례로 돌려준다. 예외를 넣어 두면 그 차례에 던진다. 받은 겹친 이름을 기록한다."""

    def __init__(self, drafts: list[MenuImproveDraft | Exception]):
        self._drafts = list(drafts)
        self.rejected_names: list[str | None] = []

    def write(self, context, rejected_name=None) -> MenuImproveDraft:
        self.rejected_names.append(rejected_name)
        result = self._drafts.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeSpring, writer: FakeWriter) -> dict:
    return build_menu_improve_graph(spring, writer).invoke(dict(START_INPUT))
