"""매출 AI 분석 품질 평가 (#472). 공통 방식 · 채점은 evals/common.py.

    cd ai
    python -m evals.sales_analysis                     # 입력마다 3번 (실제 모델, 과금)
    python -m evals.sales_analysis --repetitions 1

- 입력: 계약 예시 + evals/data/sales-analysis/*.json (저장소에 없다, .gitignore. 평가하는 사람이 따로 가진다). 기간 · 단계는 맥락의 값을 쓴다
- 가짜 Spring: tests/sales_analysis_fakes.py
"""

import json
import sys
from collections.abc import Callable
from pathlib import Path

from app.graphs.sales_analysis import GRAPH_VERSION, AnalysisWriter, LlmAnalysisWriter
from app.models.sales_analysis import SalesAnalysisContext
from evals.common import RecordingWriter, Target, graph_outputs, load_example, run_eval
from tests.sales_analysis_fakes import CONTRACTS, FakeSpring, run

DATASET_VERSION = 2                             # 1: 계약 예시만 / 2: + 데모 데이터 실제 맥락 9개
DATASET = f"nansogong-sales-analysis-v{DATASET_VERSION}"
DATA = Path(__file__).resolve().parent / "data" / "sales-analysis"

# 데이터셋 입력. context 는 Spring 맥락 응답 JSON 이다 (개인정보 없음).
# data/ 의 파일은 로컬 데모 데이터로 돌린 실제 작업의 맥락이다 (LangSmith 추적에서 마스킹을 거친 것)
EXAMPLES = [
    {"name": "계약 예시", "context": json.loads((CONTRACTS / "context.response.json").read_text(encoding="utf-8"))},
    *(load_example(path) for path in sorted(DATA.glob("*.json"))),
]


def workflow_request(context: dict) -> dict:
    """작업 입력의 단계 정보 (SalesAnalysisHandler.initial_state 와 같은 모양). 실제 작업이면 접수한 값이 맥락과 같다."""
    workflow = context.get("workflow") or {}
    return {
        "stage": workflow.get("stage", "COMBINED"),
        "actionTypes": workflow.get("actionTypes", []),
        "diagnosisJobId": workflow.get("diagnosisJobId"),
    }


def make_target(new_writer: Callable[[], AnalysisWriter]) -> Target:
    """데이터셋 입력 하나로 그래프를 돌리는 함수. 작성기는 실행마다 새로 만든다 (가짜 작성기는 차례를 기억한다)."""

    def target(inputs: dict) -> dict:
        context = SalesAnalysisContext.model_validate(inputs["context"])
        writer = RecordingWriter(new_writer())
        sales = inputs["context"]["sales"]
        compare = sales.get("comparePeriod")
        state = run(
            FakeSpring(context), writer,
            period={"from": sales["period"]["from"], "to": sales["period"]["to"]},
            compare_period={"from": compare["from"], "to": compare["to"]} if compare else None,
            workflow_request=workflow_request(inputs["context"]),
        )
        return graph_outputs(state, writer)

    return target


def main() -> int:
    return run_eval(
        title="매출 AI 분석",
        dataset=DATASET,
        examples=EXAMPLES,
        data_dir=DATA,
        metadata_for=lambda example: {"name": example["name"], "stage": workflow_request(example["context"])["stage"]},
        experiment_prefix="sales-analysis",
        graph_version=GRAPH_VERSION,
        target_for=lambda model, format_errors: make_target(lambda: LlmAnalysisWriter(model, format_errors)),
    )


if __name__ == "__main__":
    sys.exit(main())
