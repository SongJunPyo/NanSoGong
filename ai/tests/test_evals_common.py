"""업무별 품질 평가의 공통 부분 (#472, evals/common.py): 채점 · 평균 · 입력 대조 · 입력 파일 읽기. 실제 모델 · LangSmith 없음."""

import json
from types import SimpleNamespace

from evals.common import EVALUATORS, averages, dataset_problem, leaks_in, load_example, same_inputs

EXAMPLES = [{"name": "계약 예시", "context": {"a": 1}}, {"name": "가", "context": {"b": 2}}]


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


def test_leaks_in_inputs_are_found_without_their_values():
    examples = [*EXAMPLES, {"name": "나", "context": {"memo": "거래처 010-1234-5678", "contactName": "홍길동"}}]

    leaks = leaks_in(examples)

    assert [line.split(" (")[0] for line in leaks] == ["나: context.memo", "나: context.contactName"]
    assert not any("010-1234-5678" in line or "홍길동" in line for line in leaks)
    assert leaks_in(EXAMPLES) == []


def test_leak_report_hides_an_input_name_that_is_itself_personal_info():
    leaks = leaks_in([{"name": "거래처 010-1234-5678", "context": {}}])

    assert leaks and not any("010-1234-5678" in line for line in leaks)


def test_dataset_can_be_used_when_empty_or_same():
    assert dataset_problem("d", [], EXAMPLES, has_data_files=True) is None              # 비어 있으면 새로 채운다
    assert dataset_problem("d", list(reversed(EXAMPLES)), EXAMPLES, has_data_files=True) is None


def test_changed_inputs_ask_for_a_new_version():
    problem = dataset_problem("d", EXAMPLES, EXAMPLES[:1] + [{"name": "가", "context": {"b": 3}}], has_data_files=True)

    assert "DATASET_VERSION 을 올리세요" in problem


def test_missing_input_files_are_not_mistaken_for_changed_inputs():
    # 데이터 파일이 없는 사람에게 버전을 올리라고 하면 계약 예시 하나짜리 데이터셋이 생긴다
    for remote in (EXAMPLES, []):                   # 이미 있는 데이터셋과 대조할 때도, 새로 만들 때도 막는다
        problem = dataset_problem("d", remote, EXAMPLES[:1], has_data_files=False)

        assert "입력 파일이 없습니다" in problem and "DATASET_VERSION 을 올리지 마세요" in problem


def test_partly_missing_input_files_are_not_mistaken_for_changed_inputs():
    remote = [*EXAMPLES, {"name": "나", "context": {"c": 3}}]

    problem = dataset_problem("d", remote, EXAMPLES, has_data_files=True)

    assert "일부 없습니다" in problem and "3개" in problem and "2개" in problem


def test_input_file_keeps_only_name_and_context(tmp_path):
    path = tmp_path / "example.json"
    path.write_text(json.dumps({"name": "가", "context": {"a": 1}, "rawTrace": "올리면 안 되는 칸"}), encoding="utf-8")

    assert load_example(path) == {"name": "가", "context": {"a": 1}}
