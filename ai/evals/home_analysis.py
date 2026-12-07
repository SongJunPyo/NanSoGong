"""홈 AI 운영 분석 품질 평가 (#472). 공통 방식 · 채점은 evals/common.py.

    cd ai
    python -m evals.home_analysis                      # 입력마다 3번 (실제 모델, 과금)
    python -m evals.home_analysis --repetitions 1

- 입력: 계약 예시 + evals/data/home-analysis/*.json (저장소에 없다, .gitignore. 평가하는 사람이 따로 가진다). 기준 날짜는 맥락의 businessDate 를 쓴다 (실제 작업도 같은 값이다)
- 가짜 Spring: tests/home_analysis_fakes.py
"""

import json
import sys
from collections.abc import Callable
from pathlib import Path

from app.graphs.home_analysis import GRAPH_VERSION, HomeAnalysisWriter, LlmHomeAnalysisWriter
from app.models.home_analysis import HomeAnalysisContext
from evals.common import RecordingWriter, Target, graph_outputs, load_example, run_eval
from tests.home_analysis_fakes import CONTRACTS, FakeSpring, run

DATASET_VERSION = 1                             # 1: 계약 예시 + 데모 데이터 실제 맥락 7개
DATASET = f"nansogong-home-analysis-v{DATASET_VERSION}"
DATA = Path(__file__).resolve().parent / "data" / "home-analysis"

# 데이터셋 입력. context 는 Spring 맥락 응답 JSON 이다 (개인정보 없음).
# data/ 의 파일은 로컬 데모 데이터로 돌린 실제 작업의 맥락이다 (LangSmith 추적에서 마스킹을 거친 것)
EXAMPLES = [
    {"name": "계약 예시", "context": json.loads((CONTRACTS / "context.response.json").read_text(encoding="utf-8"))},
    *(load_example(path) for path in sorted(DATA.glob("*.json"))),
]


def make_target(new_writer: Callable[[], HomeAnalysisWriter]) -> Target:
    """데이터셋 입력 하나로 그래프를 돌리는 함수. 작성기는 실행마다 새로 만든다 (가짜 작성기는 차례를 기억한다)."""

    def target(inputs: dict) -> dict:
        context = HomeAnalysisContext.model_validate(inputs["context"])
        writer = RecordingWriter(new_writer())
        state = run(FakeSpring(context), writer, business_date=inputs["context"]["home"]["businessDate"])
        return graph_outputs(state, writer)

    return target


def main() -> int:
    return run_eval(
        title="홈 AI 운영 분석",
        dataset=DATASET,
        examples=EXAMPLES,
        data_dir=DATA,
        metadata_for=lambda example: {"name": example["name"]},
        experiment_prefix="home-analysis",
        graph_version=GRAPH_VERSION,
        target_for=lambda model, format_errors: make_target(lambda: LlmHomeAnalysisWriter(model, format_errors)),
    )


if __name__ == "__main__":
    sys.exit(main())
