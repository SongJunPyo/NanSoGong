"""실제 Spring 으로 돌리는 품질 평가의 공통 틀 (#472). evals/coupon.py · recipe.py · new_menu.py 가 쓴다.

    # 저장소 루트에서 로컬 compose 를 띄우고 데모 데이터를 넣는다 (ai/README.md 연동 스모크와 같다)
    # 🚨 DB_URL 을 비워 Spring 이 로컬 postgres 컨테이너에 붙게 한다 (.env 의 DB_URL 은 팀 공용 DB)
    DB_URL= docker compose --profile ai --profile ai-worker up -d --build
    bash infra/demo-data/load.sh local

    cd ai
    SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.<업무>      # 입력마다 3번 (실제 모델, 과금)

- 매출 · 홈 분석 평가(evals/common.py)와 달리 Spring 이 가짜가 아니다. 이 업무들은 결과 검사(쿠폰 조건 · 레시피 단위 환산 · 원가)를
  Spring 검증 API 가 하고, 그 API 는 Spring 에 있는 작업 번호로만 부를 수 있다. 그래서 실제 작업을 돌리고 결과로 채점한다
  (Spring 규칙을 Python 에 다시 만들지 않는다)
- 작업 결과 하나는 요약 dict 로 바꾼다 (Result): 통과 · 검증까지 갔는지 · 점수에서 뺄지 · 고친 횟수 · 추적 ID.
  고친 횟수는 결과 제안의 generation_context.revisions 를 로컬 DB 에서 읽는다 (화면 API 에 없는 칸)
- 채점: first_pass(고치지 않고 통과) · revisions(검증까지 간 결과의 고친 횟수) · success(통과). 모델 탓이 아닌 결과(사전 점검 · 매장 자료 부족)는 뺀다
- 다시 쓰기 원인: 평가가 끝나면 작업마다 워커 추적의 검증 단계(validate)를 LangSmith 에서 읽어 실패 사유 코드를 센다
- 모델은 로컬 워커가 부른다 (.env 의 AI_PROVIDER · AI_MODEL). 실험 메타데이터의 모델 이름도 같은 .env 에서 읽는다
- 실행은 하나씩 한다 (같은 업무 작업이 진행 중이면 Spring 이 409 · 기존 작업을 돌려준다)
- 안전 장치 · 로그인은 연동 스모크(scripts/smoke.py)와 같다: Spring 이 로컬 DB 가 아니면 시작하지 않고, 계정은 환경변수로만 받는다
- 로컬 DB 의 그 매장에 제안(승인 · 적용 전)이 쌓인다. 정리는 load.sh local
"""

import argparse
import os
from collections import Counter
from collections.abc import Callable, Iterable
from dataclasses import dataclass
from pathlib import Path
from typing import Any

import httpx

from app.config import Settings
from app.tracing import make_client
from evals.common import ENV_FILE, averages, leaks_in, same_inputs
from scripts.smoke import CannotStart, LocalDb, Spring, check_spring_uses_local_db, wait_until

Wait = Callable[..., dict | None]


# ---------- 작업 하나 ----------


def run_job(spring: Spring, start: Callable[[], dict], timeout: float, wait: Wait = wait_until) -> dict | None:
    """작업 하나를 시작하고 끝날 때까지 기다린다. 끝난 작업 보기, 제한 시간을 넘기면 None."""
    job_id = start()["jobId"]
    return wait(lambda: spring.job(job_id), timeout)


def result(*, job: dict | None, passed: bool, checked: bool, excluded: bool = False, revisions: int | None = None,
           trace_id: str | None = None, **extra) -> dict:
    """채점에 쓰는 작업 결과 요약. 글 · 조건 같은 모델 출력은 넣지 않는다 (코드 · 횟수만).

    passed: 검사를 통과해 저장됨. checked: 모델이 만든 결과가 검사까지 감 (고친 횟수를 셀 수 있음).
    excluded: 모델 탓이 아닌 결과라 점수에서 뺀다 (사전 점검 · 매장 자료 부족).
    """
    return {
        "jobId": (job or {}).get("jobId"),
        "jobStatus": (job or {}).get("status", "TIMEOUT"),
        "errorCode": (job or {}).get("errorCode"),
        "suggestionId": (job or {}).get("suggestionId"),
        "passed": passed, "checked": checked, "excluded": excluded,
        "revisions": revisions if checked else None,
        "traceId": trace_id,
        **extra,
    }


def scores(summary: dict | None, *, empty: bool) -> dict[str, int | None]:
    """결과 하나 → first_pass · revisions · success. 대상 함수가 예외로 끝났으면(empty) 실패(0), 결과가 없거나 뺄 결과면 None."""
    if empty:
        return {"first_pass": 0, "revisions": None, "success": 0}
    if summary is None or summary["excluded"]:
        return {"first_pass": None, "revisions": None, "success": None}
    return {
        "first_pass": int(summary["passed"] and summary["revisions"] == 0),
        "revisions": summary["revisions"] if summary["checked"] else None,
        "success": int(summary["passed"]),
    }


def evaluator(field: str, prefix: str = "") -> Callable[[dict], dict]:
    """outputs[field] 의 결과를 채점하는 LangSmith 평가 함수. 지표 이름 앞에 prefix 를 붙인다."""

    def evaluate(outputs: dict) -> dict:
        found = scores(outputs.get(field), empty=not outputs)
        return {"results": [{"key": f"{prefix}{key}", "score": score} for key, score in found.items()]}

    evaluate.__name__ = f"{prefix or field}_scores"
    return evaluate


# ---------- 평가가 끝난 뒤 ----------


def results_in(outputs_list: Iterable[dict]) -> list[dict]:
    """대상 함수 출력들에 든 작업 결과 요약 모두 (출력 하나에 처음 추천 · 재생성처럼 여러 개일 수 있다)."""
    return [value for outputs in outputs_list for value in outputs.values() if isinstance(value, dict) and "passed" in value]


def failure_counts(summaries: list[dict]) -> Counter:
    """통과하지 못한 결과의 끝난 모양 (오류 코드, 없으면 작업 상태 · 제안 상태)."""
    return Counter(s.get("errorCode") or s.get("status") or s["jobStatus"]
                   for s in summaries if not s["passed"] and not s["excluded"])


def validation_issue_codes(langsmith, project: str, trace_ids: Iterable[str],
                           codes_of: Callable[[dict], list[str]]) -> Counter:
    """작업마다 워커 추적의 검증 단계(validate) 출력에서 실패 사유 코드를 센다 (통과한 검증은 codes_of 가 빈 목록)."""
    counts = Counter()
    for trace_id in trace_ids:
        for run in langsmith.list_runs(project_name=project, trace_id=trace_id, filter='eq(name, "validate")'):
            counts.update(codes_of(run.outputs or {}))
    return counts


# ---------- 실행 ----------


@dataclass(frozen=True)
class LiveEval:
    title: str
    dataset: str                                # LangSmith 데이터셋 이름 (nansogong-<업무>-v<버전>)
    examples: list[dict]                        # 입력. 개인정보가 없는 값만 (그대로 올라간다)
    description: str
    experiment_prefix: str
    graph_version: str
    make_target: Callable[[Spring, LocalDb, float], Callable[[dict], dict]]
    evaluators: list[Callable[[dict], dict]]
    codes_of: Callable[[dict], list[str]]       # 검증 단계 출력 → 실패 사유 코드


def run_live_eval(spec: LiveEval) -> int:
    """명령줄을 읽고 안전 확인 → 로그인 → 데이터셋 준비 → 평가 → 결과 출력. 종료 코드 (0 끝남 · 2 하지 못함)."""
    parser = argparse.ArgumentParser(description=f"{spec.title} 품질 평가 (실제 Spring · 실제 모델, 과금)")
    parser.add_argument("--repetitions", type=int, default=3, help="입력마다 몇 번 돌릴지 (모델 답이 매번 달라서)")
    parser.add_argument("--spring-url", default="http://localhost:8080")
    parser.add_argument("--timeout", type=float, default=300, help="작업 하나를 기다리는 초 (기본 300)")
    parser.add_argument("--env-file", type=Path, default=ENV_FILE, help="읽을 .env (기본: 저장소 루트의 .env)")
    args = parser.parse_args()
    if args.repetitions < 1:
        parser.error("--repetitions 는 1 이상")

    settings = Settings(_env_file=args.env_file)
    login_id, password = os.environ.get("SMOKE_LOGIN_ID"), os.environ.get("SMOKE_PASSWORD")
    leaks = leaks_in(spec.examples)
    try:
        if not login_id or not password:
            raise CannotStart("SMOKE_LOGIN_ID · SMOKE_PASSWORD 환경변수가 없습니다")
        if not settings.langsmith_api_key.get_secret_value():
            raise CannotStart("LANGSMITH_API_KEY 가 없습니다 (환경변수 또는 .env)")
        if leaks:                               # LangSmith 를 부르기 전에 멈춘다
            raise CannotStart("입력에 개인정보 · 비밀값으로 보이는 곳이 있어 올리지 않습니다: " + ", ".join(leaks))
        check_spring_uses_local_db()
        spring = Spring(args.spring_url)
        spring.login(login_id, password)
    except CannotStart as reason:
        print(f"시작하지 못했습니다: {reason}")
        return 2

    client = make_client(settings.langsmith_api_key.get_secret_value())
    if not client.has_dataset(dataset_name=spec.dataset):
        client.create_dataset(spec.dataset, description=spec.description)
    remote = [example.inputs for example in client.list_examples(dataset_name=spec.dataset)]
    if remote and not same_inputs(remote, spec.examples):
        print(f"LangSmith 데이터셋 {spec.dataset} 의 입력이 EXAMPLES 와 다릅니다. DATASET_VERSION 을 올리세요")
        return 2
    if not remote:
        client.create_examples(dataset_name=spec.dataset, examples=[
            {"inputs": example, "metadata": {"name": example["name"]}} for example in spec.examples])

    try:
        target = spec.make_target(spring, LocalDb(), args.timeout)
        results = client.evaluate(
            target,
            data=spec.dataset,
            evaluators=spec.evaluators,
            experiment_prefix=spec.experiment_prefix,
            metadata={"model": settings.model_name(), "graphVersion": spec.graph_version, "dataset": spec.dataset},
            num_repetitions=args.repetitions,
            max_concurrency=0,                  # 하나씩
        )
        rows = list(results)
    except (httpx.HTTPError, RuntimeError) as error:
        print(f"평가를 준비 · 실행하지 못했습니다: {type(error).__name__}: {error}")
        return 2
    if not rows:
        print("평가한 실행이 없습니다. 통과가 아닙니다 (데이터셋 내용을 확인하세요)")
        return 2

    outputs_list = [row["run"].outputs or {} for row in rows]
    summaries = results_in(outputs_list)
    print(f"모델 {settings.model_name()} · {spec.graph_version} · 매장 {spring.store_id} · 실행 {len(rows)}개 · 작업 {len(summaries)}건")
    for key, value in averages(rows).items():
        print(f"  {key}: {value:.2f}")
    report(outputs_list, summaries)
    trace_ids = [s["traceId"] for s in summaries if s["traceId"]]
    codes = validation_issue_codes(client, settings.langsmith_project, trace_ids, spec.codes_of)
    if codes:
        print("  검증 실패 사유 (다시 쓰기 원인, 검증 단계마다): " + ", ".join(f"{c} {n}" for c, n in codes.most_common()))
    print(f"실험 {results.experiment_name}: {results.url or 'LangSmith → Datasets & Experiments'}")
    return 0


def report(outputs_list: list[dict], summaries: list[dict]) -> None:
    failed = sum(1 for outputs in outputs_list if not outputs)
    if failed:
        print(f"  오류로 끝난 실행: {failed}개 (LangSmith 에서 실행의 오류를 확인하세요)")
    excluded = sum(1 for s in summaries if s["excluded"])
    if excluded:
        print(f"  점수에서 뺀 결과: {excluded}건 (사전 점검 · 매장 자료 부족. 매장 데이터를 확인하세요)")
    failures = failure_counts(summaries)
    if failures:
        print("  통과하지 못한 결과: " + ", ".join(f"{code} {count}" for code, count in failures.most_common()))


def record_of(db: LocalDb, job: dict | None) -> tuple[str | None, int | None]:
    """끝난 작업의 (추적 ID, 결과 제안의 고친 횟수). 시간을 넘긴 작업이면 (None, None)."""
    if job is None:
        return None, None
    return db.job_record(job["jobId"])


def by_name(rows: list[dict[str, Any]], name: str, kind: str) -> dict[str, Any]:
    """이름으로 하나 찾기 (데모 데이터의 번호는 DB 마다 다를 수 있어 입력은 이름으로 적는다)."""
    found = [row for row in rows if row["name"] == name]
    if not found:
        raise RuntimeError(f"이 매장에 {kind} '{name}' 이 없습니다 (데모 데이터를 확인하세요)")
    return found[0]
