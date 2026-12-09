"""업무별 품질 평가(evals/*.py)가 같이 쓰는 것 (#472). 실제 모델로 그래프를 돌려 LangSmith Experiments 에 점수를 남긴다.

- 실제로 부르는 것: 모델(.env 의 AI_PROVIDER · AI_MODEL · 키)과 LangSmith(.env 의 LANGSMITH_API_KEY). Spring 은 가짜다
  (업무별 tests/*_fakes.py: 데이터셋의 맥락을 그대로 돌려주고 저장은 기록만 한다)
- 추적은 마스킹 Client(app.tracing.make_client)로만 보낸다. 그래프 안의 LangChain 추적도 같은 Client 를 이어받는다
- 데이터셋 예시는 마스킹을 거치지 않고 올라간다. 그래서 LangSmith 를 부르기 전에 입력을 추적 점검(find_leaks)으로 검사해 걸리면 멈춘다
- 데이터셋이 LangSmith 에 없으면 입력(examples)으로 만든다. 있으면 입력이 같은지 대조하고, 다르면 멈춘다.
  업무별 입력(계약 예시 · evals/data/<업무>/*.json)이 바뀌면 그 업무의 DATASET_VERSION 을 올려 새 데이터셋을 만든다
- 채점은 그래프의 결과만 본다 (과금 없음): 첫 응답 통과 · 다시 쓰기 횟수 · 최종 성공. 토큰 · 시간은 LangSmith 가 기록한다.
  결과 종류가 AnalysisOutcome(저장 · 형식 오류 · 검사 실패)인 그래프에 쓴다 (매출 분석 · 홈 분석)
- pytest 는 tests/ 만 모으므로 CI 가 evals/ 를 돌리지 않는다. 채점 · 대상 함수는 tests/test_evals_*.py 가 가짜 작성기로 확인한다
"""

import argparse
import json
from collections import defaultdict
from collections.abc import Callable
from pathlib import Path
from typing import Any

from app.config import Settings
from app.graphs.sales_analysis import AnalysisOutcome
from app.tracing import make_client, mask
from app.worker import FORMAT_ERRORS, api_key, build_chat_model
from scripts.check_traces import find_leaks

ENV_FILE = Path(__file__).resolve().parents[2] / ".env"
Target = Callable[[dict], dict]


def load_example(path: Path) -> dict:
    """입력 파일 하나 { "name", "context" }. 다른 칸은 LangSmith 로 올리지 않는다."""
    data = json.loads(path.read_text(encoding="utf-8"))
    return {"name": data["name"], "context": data["context"]}


def same_inputs(remote: list[dict], local: list[dict]) -> bool:
    """LangSmith 데이터셋의 입력이 로컬 입력과 같은가 (순서는 보지 않는다)."""
    def key(examples):
        return sorted(json.dumps(example, sort_keys=True, ensure_ascii=False) for example in examples)
    return key(remote) == key(local)


class RecordingWriter:
    """작성기를 감싸 다시 쓸 때 받은 문제 목록을 모은다 (다시 쓰기 원인을 셀 때 쓴다)."""

    def __init__(self, writer):
        self._writer = writer
        self.problems: list[list[str]] = []

    def write(self, context, previous=None, problems=None):
        if problems:
            self.problems.append(list(problems))
        return self._writer.write(context, previous, problems)


def graph_outputs(state: dict[str, Any], writer: RecordingWriter) -> dict:
    """그래프가 끝난 상태 → 대상 함수의 출력 (채점 함수가 읽는 모양)."""
    return {
        "outcome": state["outcome"],
        "revisions": state.get("revisions", 0),
        "problems": writer.problems,                 # 다시 쓰기마다 받은 문제 목록
        "draft": state.get("draft"),
    }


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


def leaks_in(examples: list[dict]) -> list[str]:
    """입력에서 개인정보 · 비밀값으로 보이는 곳 (입력 이름 · 칸 위치 · 검사 종류. 값은 넣지 않는다). 빈 목록이면 통과.

    데이터셋 예시는 마스킹 Client 의 마스킹을 거치지 않고 그대로 올라가서, 올리기 전에 추적 점검과 같은 검사를 한다.
    """
    # 입력 이름도 검사 대상이라 이름은 가려서 쓴다
    return [f"{mask(example['name'])}: {path} ({kind})" for example in examples for path, kind in find_leaks(example)]


def dataset_problem(dataset: str, remote: list[dict], local: list[dict], has_data_files: bool) -> str | None:
    """LangSmith 데이터셋을 이대로 쓰면 안 되는 이유. None 이면 써도 된다 (비어 있으면 새로 채운다).

    입력 파일이 없거나 일부만 있는 사람에게 버전을 올리라고 하면 입력이 빠진 데이터셋이 새로 생긴다. 그 경우는 따로 안내한다.
    """
    if not has_data_files:                      # 계약 예시뿐이다. 새 데이터셋을 만들 때도 막는다
        return "evals/data/ 입력 파일이 없습니다. 입력 파일을 받아 넣으세요 (DATASET_VERSION 을 올리지 마세요)"
    if not remote or same_inputs(remote, local):
        return None
    local_names, remote_names = {e["name"] for e in local}, {e["name"] for e in remote}
    if local_names < remote_names:
        return (f"입력 파일이 일부 없습니다 (LangSmith 데이터셋 {dataset} 은 {len(remote_names)}개, 이 PC 는 {len(local_names)}개). "
                "빠진 파일을 받아 넣으세요 (DATASET_VERSION 을 올리지 마세요)")
    return f"LangSmith 데이터셋 {dataset} 의 입력이 지금 입력 파일과 다릅니다. DATASET_VERSION 을 올리세요"


def run_eval(
    *,
    title: str,
    dataset: str,
    examples: list[dict],
    data_dir: Path | None,
    metadata_for: Callable[[dict], dict],
    experiment_prefix: str,
    graph_version: str,
    target_for: Callable[[Any, tuple[type[Exception], ...]], Target],
    evaluators: list[Callable[[dict], dict]] = EVALUATORS,
    report: Callable[[list[dict]], None] | None = None,
) -> int:
    """명령줄을 읽고 입력 검사 → 데이터셋 준비 → 평가 → 평균 출력. 종료 코드를 돌려준다 (0 끝남 · 2 하지 못함).

    data_dir: 업무의 입력 파일 폴더 (evals/data/<업무>). 입력이 모두 코드에 있는 업무(메뉴 개선)는 None.
    metadata_for: 입력 하나 → 데이터셋 예시의 메타데이터. target_for: (모델, 형식 오류) → 대상 함수.
    evaluators: 채점 함수 (기본: 결과 종류가 AnalysisOutcome 인 업무용). report: 실행 출력들 → 평균 뒤에 더 찍을 것.
    """
    parser = argparse.ArgumentParser(description=f"{title} 품질 평가 (실제 모델, 과금)")
    parser.add_argument("--repetitions", type=int, default=3, help="입력마다 몇 번 돌릴지 (모델 답이 매번 달라서)")
    args = parser.parse_args()
    if args.repetitions < 1:
        parser.error("--repetitions 는 1 이상")
    settings = Settings(_env_file=ENV_FILE)
    if not api_key(settings) or not settings.langsmith_api_key.get_secret_value():
        print("모델 키와 LANGSMITH_API_KEY 가 필요합니다 (환경변수 또는 저장소 .env)")
        return 2

    leaks = leaks_in(examples)
    if leaks:                                   # LangSmith 를 부르기 전에 멈춘다
        print("입력에 개인정보 · 비밀값으로 보이는 곳이 있어 올리지 않습니다:", *leaks, sep="\n  ")
        return 2

    client = make_client(settings.langsmith_api_key.get_secret_value())
    if not client.has_dataset(dataset_name=dataset):
        client.create_dataset(dataset, description=f"{title} 평가 입력 (Spring 맥락 응답, #472)")
    remote = [example.inputs for example in client.list_examples(dataset_name=dataset)]
    problem = dataset_problem(dataset, remote, examples, has_data_files=data_dir is None or any(data_dir.glob("*.json")))
    if problem:
        print(problem)
        return 2
    if not remote:                              # 처음이거나, 만들다 실패해 빈 데이터셋만 남은 경우
        client.create_examples(
            dataset_name=dataset,
            examples=[{"inputs": example, "metadata": metadata_for(example)} for example in examples],
        )

    target = target_for(build_chat_model(settings), FORMAT_ERRORS[settings.ai_provider])
    results = client.evaluate(
        target,
        data=dataset,
        evaluators=evaluators,
        experiment_prefix=experiment_prefix,
        metadata={"model": settings.model_name(), "graphVersion": graph_version, "dataset": dataset},
        num_repetitions=args.repetitions,
    )
    rows = list(results)
    if not rows:
        print("평가한 실행이 없습니다. 통과가 아닙니다 (데이터셋 내용을 확인하세요)")
        return 2
    print(f"모델 {settings.model_name()} · {graph_version} · 실행 {len(rows)}개")
    for key, value in averages(rows).items():
        print(f"  {key}: {value:.2f}")
    if report:
        report([row["run"].outputs or {} for row in rows])
    print(f"실험 {results.experiment_name}: {results.url or 'LangSmith → Datasets & Experiments'}")
    return 0
