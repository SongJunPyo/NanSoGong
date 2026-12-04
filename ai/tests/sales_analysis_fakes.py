"""매출 AI 분석 테스트용 가짜 Spring · 가짜 작성기와 계약 예시 값. 네트워크 · 과금 없이 그래프를 돌린다.

가짜 Spring 은 계약 예시(contracts/sales-analysis/context.response.json)를 그대로 돌려준다.
예시 맥락: 매출 20,000원 → 15,000원 (-25.0%), 부족한 자료 EXPENSE_UNCONFIRMED · COMPARE_EXPENSE_UNCONFIRMED,
검토 대기 제안 123번(쿠폰).
"""

import json
from pathlib import Path

from app.graphs.sales_analysis import build_sales_analysis_graph
from app.models.job import JobReport
from app.models.sales_analysis import SalesAnalysisContext, SalesAnalysisDraft, SalesAnalysisResult

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "sales-analysis"


def load(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def change_fields(value, path: tuple[str, ...] = ()) -> set[str]:
    """맥락에서 증감 칸에 든 값의 경로 (목록의 순번은 뺀다). 매출 · 홈 검사 테스트가 계약 예시의 증감 칸 목록을 지키는 데 쓴다.

    증감 방향 검사와 같은 이름 규칙으로 찾는다: 이름이 Change 로 끝나는 칸 아래의 모든 값, 이름이 RatePoint 로 끝나는 칸.
    """
    if isinstance(value, dict):
        return set().union(*(change_fields(child, (*path, key)) for key, child in value.items()))
    if isinstance(value, list):
        return set().union(*(change_fields(child, path) for child in value))
    found = any(part.endswith("Change") for part in path) or path[-1].endswith("RatePoint")
    return {".".join(path)} if found else set()


CONTEXT = SalesAnalysisContext.model_validate(load("context.response.json"))
PERIOD ={"from": "2026-11-02", "to": "2026-11-03"}
COMPARE_PERIOD = {"from": "2026-10-26", "to": "2026-10-27"}
START_INPUT = {"job_id": 1, "period": PERIOD, "compare_period": COMPARE_PERIOD}


def draft(observed: str = "매출이 25% 줄었습니다", suggestion_id: int | None = 123) -> SalesAnalysisDraft:
    return SalesAnalysisDraft.model_validate({
        "causes": [{"observed": observed, "basis": "10월 26일 ~ 27일 매출 20,000원 대비", "kind": "OBSERVED", "category": "SALES_TREND"}],
        "actions": [
            {"type": "COUPON", "title": "검토 대기 중인 쿠폰 확인", "reason": "매출이 줄었습니다", "suggestionId": suggestion_id, "category": "PROMOTION"},
            {"type": "REVIEW", "title": "11월 비용 입력 확인", "reason": "확인하지 않은 비용이 있습니다", "suggestionId": None, "category": "COST_LABOR"},
        ],
    })


GOOD = draft()
BAD_NUMBER = draft("매출이 12% 줄었습니다")       # 12 는 맥락에 없다
BAD_NUMBER_PROBLEMS = ["원인 1: 받은 자료에 없는 숫자 12"]


class FakeSpring:
    """맥락을 돌려주고 받은 결과 저장 · 진행 보고를 기록한다. context · save_error 에 예외를 넣으면 그때 던진다."""

    def __init__(self, context: SalesAnalysisContext | Exception = CONTEXT, save_error: Exception | None = None):
        self._context = context
        self._save_error = save_error
        self.context_calls = 0
        self.results: list[SalesAnalysisResult] = []
        self.reports: list[tuple[int, JobReport]] = []      # 워커 테스트용 진행 보고 기록

    def get_sales_analysis_context(self, job_id: int) -> SalesAnalysisContext:
        self.context_calls += 1
        if isinstance(self._context, Exception):
            raise self._context
        return self._context

    def save_analysis_result(self, job_id: int, result: SalesAnalysisResult) -> None:
        if self._save_error is not None:
            raise self._save_error
        self.results.append(result)

    def report(self, job_id: int, report: JobReport) -> None:
        self.reports.append((job_id, report))


class FakeWriter:
    """drafts 에 넣은 결과를 차례로 돌려준다. 예외를 넣어 두면 그 차례에 던진다.

    calls 에 받은 (앞에서 쓴 결과, 검사에서 나온 문제)를 기록한다. 처음 쓸 때는 (None, None).
    """

    def __init__(self, drafts: list[SalesAnalysisDraft | Exception]):
        self._drafts = list(drafts)
        self.calls: list[tuple[SalesAnalysisDraft | None, list[str] | None]] = []

    def write(self, context, previous=None, problems=None) -> SalesAnalysisDraft:
        self.calls.append((previous, problems))
        result = self._drafts.pop(0)
        if isinstance(result, Exception):
            raise result
        return result


def run(spring: FakeSpring, writer: FakeWriter, **start) -> dict:
    return build_sales_analysis_graph(spring, writer).invoke({**START_INPUT, **start})
