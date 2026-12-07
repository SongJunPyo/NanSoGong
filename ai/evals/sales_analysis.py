"""매출 AI 분석 품질 평가 (#472). 실제 모델로 그래프를 돌려 LangSmith Experiments 에 점수를 남긴다.

    cd ai
    python -m evals.sales_analysis                     # 입력마다 3번 (실제 모델, 과금)
    python -m evals.sales_analysis --repetitions 1

- 실제로 부르는 것: 모델(.env 의 AI_PROVIDER · AI_MODEL · 키)과 LangSmith(.env 의 LANGSMITH_API_KEY). Spring 은 가짜다
  (데이터셋의 맥락을 그대로 돌려주고 저장은 기록만 한다, tests/sales_analysis_fakes.py)
- 추적은 마스킹 Client(app.tracing.make_client)로만 보낸다. 그래프 안의 LangChain 추적도 같은 Client 를 이어받는다
- 데이터셋(DATASET)이 LangSmith 에 없으면 EXAMPLES 로 만든다. 있으면 입력이 EXAMPLES 와 같은지 대조하고, 다르면 멈춘다.
  EXAMPLES(계약 예시 · evals/data/sales-analysis/*.json)가 바뀌면 DATASET_VERSION 을 올려 새 데이터셋을 만든다
- 채점은 그래프의 결과만 본다 (과금 없음): 첫 응답 통과 · 다시 쓰기 횟수 · 최종 성공. 토큰 · 시간은 LangSmith 가 기록한다
- pytest 는 tests/ 만 모으므로 CI 가 이 파일을 돌리지 않는다. 채점 · 대상 함수는 tests/test_evals_sales_analysis.py 가 가짜 작성기로 확인한다
"""

import argparse
import json
import sys
from collections import defaultdict
from collections.abc import Callable
from pathlib import Path

from app.config import Settings
from app.graphs.sales_analysis import GRAPH_VERSION, AnalysisOutcome, AnalysisWriter, LlmAnalysisWriter
from app.models.sales_analysis import SalesAnalysisContext
from app.tracing import make_client
from app.worker import FORMAT_ERRORS, api_key, build_chat_model
from tests.sales_analysis_fakes import CONTRACTS, FakeSpring, run

DATASET_VERSION = 2                             # 1: 계약 예시만 / 2: + 데모 데이터 실제 맥락 9개
DATASET = f"nansogong-sales-analysis-v{DATASET_VERSION}"
DATA = Path(__file__).resolve().parent / "data" / "sales-analysis"


def _load(path: Path) -> dict:
    """입력 파일 하나 { "name", "context" }. 다른 칸은 LangSmith 로 올리지 않는다."""
    data = json.loads(path.read_text(encoding="utf-8"))
    return {"name": data["name"], "context": data["context"]}


# 데이터셋 입력. context 는 Spring 맥락 응답 JSON 이다 (개인정보 없음). 기간 · 단계는 맥락의 값을 쓴다.
# data/ 의 파일은 로컬 데모 데이터로 돌린 실제 작업의 맥락이다 (LangSmith 추적에서 마스킹을 거친 것)
EXAMPLES = [
    {"name": "계약 예시", "context": json.loads((CONTRACTS / "context.response.json").read_text(encoding="utf-8"))},
    *(_load(path) for path in sorted(DATA.glob("*.json"))),
]


def same_inputs(remote: list[dict], local: list[dict]) -> bool:
    """LangSmith 데이터셋의 입력이 EXAMPLES 와 같은가 (순서는 보지 않는다)."""
    def key(examples):
        return sorted(json.dumps(example, sort_keys=True, ensure_ascii=False) for example in examples)
    return key(remote) == key(local)


def workflow_request(context: dict) -> dict:
    """작업 입력의 단계 정보 (SalesAnalysisHandler.initial_state 와 같은 모양). 실제 작업이면 접수한 값이 맥락과 같다."""
    workflow = context.get("workflow") or {}
    return {
        "stage": workflow.get("stage", "COMBINED"),
        "actionTypes": workflow.get("actionTypes", []),
        "diagnosisJobId": workflow.get("diagnosisJobId"),
    }


class RecordingWriter:
    """작성기를 감싸 다시 쓸 때 받은 문제 목록을 모은다 (다시 쓰기 원인을 셀 때 쓴다)."""

    def __init__(self, writer: AnalysisWriter):
        self._writer = writer
        self.problems: list[list[str]] = []

    def write(self, context, previous=None, problems=None):
        if problems:
            self.problems.append(list(problems))
        return self._writer.write(context, previous, problems)


def make_target(new_writer: Callable[[], AnalysisWriter]) -> Callable[[dict], dict]:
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
        return {
            "outcome": state["outcome"],
            "revisions": state.get("revisions", 0),
            "problems": writer.problems,             # 다시 쓰기마다 받은 문제 목록
            "draft": state.get("draft"),
        }

    return target


# 대상 함수가 예외로 끝난 실행(모델 사용 한도 · 연결 오류 등)은 outputs 가 비어 있다. 그 실행도 실패로 센다
def first_pass(outputs: dict) -> dict:
    """다시 쓰기 없이 출력 검사를 통과해 저장까지 갔으면 1."""
    ok = outputs.get("outcome") == AnalysisOutcome.SAVED and outputs.get("revisions") == 0
    return {"key": "first_pass", "score": int(ok)}


def revisions(outputs: dict) -> dict:
    """출력 검사까지 간 실행만 센다. 형식 오류 · 예외로 끝난 실행을 0 으로 세면 실패가 많을수록 좋아 보인다."""
    checked = outputs.get("outcome") in (AnalysisOutcome.SAVED, AnalysisOutcome.VALIDATION_FAILED)
    return {"key": "revisions", "score": outputs["revisions"] if checked else None}


def success(outputs: dict) -> dict:
    """한도 안에 통과해 저장까지 갔으면 1."""
    return {"key": "success", "score": int(outputs.get("outcome") == AnalysisOutcome.SAVED)}


EVALUATORS = [first_pass, revisions, success]


def averages(rows: list[dict]) -> dict[str, float]:
    """채점 결과 행들 → 지표별 평균. 행 하나는 evaluate() 결과의 한 줄이다. 점수가 없는(None) 것은 뺀다."""
    scores = defaultdict(list)
    for row in rows:
        for result in row["evaluation_results"]["results"]:
            if result.score is not None:
                scores[result.key].append(result.score)
    return {key: sum(values) / len(values) for key, values in scores.items()}


def main() -> int:
    parser = argparse.ArgumentParser(description="매출 AI 분석 품질 평가 (실제 모델, 과금)")
    parser.add_argument("--repetitions", type=int, default=3, help="입력마다 몇 번 돌릴지 (모델 답이 매번 달라서)")
    args = parser.parse_args()
    if args.repetitions < 1:
        parser.error("--repetitions 는 1 이상")
    settings = Settings(_env_file=Path(__file__).resolve().parents[2] / ".env")
    if not api_key(settings) or not settings.langsmith_api_key.get_secret_value():
        print("모델 키와 LANGSMITH_API_KEY 가 필요합니다 (환경변수 또는 저장소 .env)")
        return 2

    client = make_client(settings.langsmith_api_key.get_secret_value())
    if not client.has_dataset(dataset_name=DATASET):
        client.create_dataset(DATASET, description="매출 AI 분석 평가 입력 (Spring 맥락 응답, #472)")
    remote = [example.inputs for example in client.list_examples(dataset_name=DATASET)]
    if remote and not same_inputs(remote, EXAMPLES):
        print(f"LangSmith 데이터셋 {DATASET} 의 입력이 지금 EXAMPLES 와 다릅니다. DATASET_VERSION 을 올리세요")
        return 2
    if not remote:                              # 처음이거나, 만들다 실패해 빈 데이터셋만 남은 경우
        client.create_examples(
            dataset_name=DATASET,
            examples=[
                {"inputs": example, "metadata": {"name": example["name"], "stage": workflow_request(example["context"])["stage"]}}
                for example in EXAMPLES
            ],
        )

    chat_model = build_chat_model(settings)
    format_errors = FORMAT_ERRORS[settings.ai_provider]
    results = client.evaluate(
        make_target(lambda: LlmAnalysisWriter(chat_model, format_errors)),
        data=DATASET,
        evaluators=EVALUATORS,
        experiment_prefix="sales-analysis",
        metadata={"model": settings.model_name(), "graphVersion": GRAPH_VERSION, "dataset": DATASET},
        num_repetitions=args.repetitions,
    )
    rows = list(results)
    if not rows:
        print("평가한 실행이 없습니다. 통과가 아닙니다 (데이터셋 내용을 확인하세요)")
        return 2
    print(f"모델 {settings.model_name()} · {GRAPH_VERSION} · 실행 {len(rows)}개")
    for key, value in averages(rows).items():
        print(f"  {key}: {value:.2f}")
    print(f"실험 {results.experiment_name}: {results.url or 'LangSmith → Datasets & Experiments'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
