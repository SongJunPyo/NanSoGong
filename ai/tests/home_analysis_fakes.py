"""홈 AI 운영 분석 테스트용 가짜 Spring · 가짜 작성기와 계약 예시 값. 네트워크 · 과금 없이 그래프를 돌린다.

가짜 Spring 은 계약 예시(contracts/home-analysis/context.response.json)를 그대로 돌려준다.
예시 맥락: 기준 날짜 2026-12-02, 우유 부족 · 원두 확인 필요 · 바닐라 시럽 초기 재고 없음(INVENTORY_NOT_INITIALIZED),
미입고 발주 1건, 결정 대기 제안 123번(쿠폰) · 124번(발주).
"""

import json
from pathlib import Path

from app.graphs.home_analysis import build_home_analysis_graph
from app.models.home_analysis import HomeAnalysisContext, HomeAnalysisDraft, HomeAnalysisResult
from app.models.job import JobReport

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "home-analysis"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


CONTEXT = HomeAnalysisContext.model_validate(load("context.response.json"))
BUSINESS_DATE = "2026-12-02"
START_INPUT = {"job_id": 1, "business_date": BUSINESS_DATE}


def context_with(**home) -> HomeAnalysisContext:
    """예시 맥락에서 home 의 일부 칸만 바꾼 맥락."""
    example = load("context.response.json")
    return HomeAnalysisContext.model_validate({**example, "home": {**example["home"], **home}})


def draft(summary=("오늘 처리할 일이 있어요",), tasks=(), conflicts=()) -> HomeAnalysisDraft:
    return HomeAnalysisDraft.model_validate({"summary": list(summary), "tasks": list(tasks), "conflicts": list(conflicts)})


def conflict(kind: str = "STOCK_SHORTAGE", suggestion_id: int = 123, related: int | None = None) -> dict:
    return {"kind": kind, "suggestionId": suggestion_id, "relatedSuggestionId": related, "reason": "부족한 우유를 더 써요"}


# 계약 예시 결과에서 쓰는 쪽이 만드는 칸 (요약 3줄 · 처리할 일 3개 · 제안 충돌 1개)
GOOD = HomeAnalysisDraft.model_validate({key: load("result.request.json")[key] for key in ("summary", "tasks", "conflicts")})
BAD_NUMBER = draft(["오늘 매출이 37% 줄었어요"])          # 37 은 맥락에 없다
BAD_NUMBER_PROBLEMS = ["요약 1: 받은 자료에 없는 숫자 37"]


class FakeSpring:
    """맥락을 돌려주고 받은 결과 저장 · 진행 보고를 기록한다. context · save_error 에 예외를 넣으면 그때 던진다."""

    def __init__(self, context: HomeAnalysisContext | Exception = CONTEXT, save_error: Exception | None = None):
        self._context = context
        self._save_error = save_error
        self.context_calls = 0
        self.results: list[HomeAnalysisResult] = []
        self.reports: list[tuple[int, JobReport]] = []      # 워커 테스트용 진행 보고 기록

    def get_home_analysis_context(self, job_id: int) -> HomeAnalysisContext:
        self.context_calls += 1
        if isinstance(self._context, Exception):
            raise self._context
        return self._context

    def save_home_analysis_result(self, job_id: int, result: HomeAnalysisResult) -> None:
        if self._save_error is not None:
            raise self._save_error
        self.results.append(result)

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))


class FakeWriter:
    """drafts 에 넣은 결과를 차례로 돌려준다. 예외를 넣어 두면 그 차례에 던진다.

    calls 에 받은 (앞에서 쓴 결과, 검사에서 나온 문제)를, contexts 에 받은 맥락을 기록한다. 처음 쓸 때는 (None, None).
    """

    def __init__(self, drafts: list[HomeAnalysisDraft | Exception]):
        self._drafts = list(drafts)
        self.calls: list[tuple[HomeAnalysisDraft | None, list[str] | None]] = []
        self.contexts: list[HomeAnalysisContext] = []

    def write(self, context, previous=None, problems=None) -> HomeAnalysisDraft:
        self.calls.append((previous, problems))
        self.contexts.append(context)
        result = self._drafts.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeSpring, writer: FakeWriter, **start) -> dict:
    return build_home_analysis_graph(spring, writer).invoke({**START_INPUT, **start})
