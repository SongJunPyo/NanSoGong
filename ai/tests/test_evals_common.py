"""업무별 품질 평가의 공통 부분 (#472, evals/common.py): 채점 · 평균 · 입력 대조 · 입력 파일 읽기. 실제 모델 · LangSmith 없음."""

import json
from types import SimpleNamespace

from evals.common import EVALUATORS, averages, load_example, same_inputs


def test_run_that_raised_counts_as_failure():
    # 대상 함수가 예외로 끝나면 LangSmith 는 빈 outputs 로 채점한다
    scores = {result["key"]: result["score"] for result in (evaluator({}) for evaluator in EVALUATORS)}

    assert scores == {"first_pass": 0, "revisions": None, "success": 0}


def test_averages_per_metric():
    def row(**scores):
        results = [SimpleNamespace(key=key, score=score) for key, score in scores.items()]
        return {"evaluation_results": {"results": results}}

    rows = [
        row(first_pass=1, revisions=0, success=1),
        row(first_pass=0, revisions=2, success=0),
        row(first_pass=0, revisions=None, success=0),       # 형식 오류 · 예외로 끝난 실행
    ]

    assert averages(rows) == {"first_pass": 1 / 3, "revisions": 1.0, "success": 1 / 3}


def test_dataset_inputs_are_compared_regardless_of_order():
    examples = [{"name": "가", "context": {"a": 1}}, {"name": "나", "context": {"b": [1, 2]}}]
    changed = [{**examples[0], "name": "바뀐 이름"}, examples[1]]

    assert same_inputs(list(reversed(examples)), examples)
    assert not same_inputs(changed, examples)
    assert not same_inputs(examples[1:], examples)


def test_input_file_keeps_only_name_and_context(tmp_path):
    path = tmp_path / "example.json"
    path.write_text(json.dumps({"name": "가", "context": {"a": 1}, "rawTrace": "올리면 안 되는 칸"}), encoding="utf-8")

    assert load_example(path) == {"name": "가", "context": {"a": 1}}
