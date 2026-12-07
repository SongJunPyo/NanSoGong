"""쿠폰 제안 품질 평가 (#472). 실제 Spring 의 쿠폰 조건 검증으로 채점해 LangSmith Experiments 에 남긴다.

    # 저장소 루트에서 로컬 compose 를 띄우고 데모 데이터를 넣는다 (ai/README.md 연동 스모크와 같다)
    # 🚨 DB_URL 을 비워 Spring 이 로컬 postgres 컨테이너에 붙게 한다 (.env 의 DB_URL 은 팀 공용 DB)
    DB_URL= docker compose --profile ai --profile ai-worker up -d --build
    bash infra/demo-data/load.sh local

    cd ai
    SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.coupon        # 입력마다 3번 (실제 모델, 과금)
    python -m evals.coupon --repetitions 1

- 매출 · 홈 분석 평가와 달리 Spring 이 가짜가 아니다. 쿠폰 조건은 Spring 검증 API 가 마진 · 판매가 · 원가 · 예산 · 기간 충돌을
  계산해 통과를 정하고, 그 API 는 Spring 에 있는 작업 번호로만 부를 수 있다. 그래서 실제 쿠폰 작업을 돌리고 저장된 제안으로 채점한다
  (Spring 규칙을 Python 에 다시 만들지 않는다)
- 입력 = 사장님 재생성 요청 문장. 실행 하나: 처음 추천 작업 → 그 제안에 재생성 요청 → 두 결과를 읽는다.
  재생성하면 기준 제안은 다시 쓸 수 없어 실행마다 처음 추천부터 새로 만든다. 처음 추천도 initial_* 지표로 함께 채점한다
- 모델은 로컬 워커가 부른다 (.env 의 AI_PROVIDER · AI_MODEL). 실험 메타데이터의 모델 이름도 같은 .env 에서 읽는다
- 사전 점검(PRECHECK)에 걸린 결과는 모델을 부르지 않은 것이라 점수에서 뺀다. 매장 쿠폰 설정 · 목표 · 예산을 채운 뒤 다시 돌린다
- 실행은 하나씩 한다 (같은 매장에 쿠폰 작업이 진행 중이면 재생성이 409)
- 안전 장치 · 로그인은 연동 스모크(scripts/smoke.py)와 같다: Spring 이 로컬 DB 가 아니면 시작하지 않고, 계정은 환경변수로만 받는다
- 로컬 DB 의 그 매장에 쿠폰 제안(승인 전)이 쌓인다. 승인하지 않으므로 쿠폰은 생기지 않는다. 정리는 load.sh local
- pytest 는 tests/test_evals_coupon.py 가 요약 · 채점 함수와 실행 흐름을 가짜 Spring 으로 확인한다. CI 는 이 파일을 돌리지 않는다
"""

import argparse
import os
import sys
from collections import Counter
from collections.abc import Callable
from pathlib import Path

import httpx

from app.config import Settings
from app.graphs.coupon import GRAPH_VERSION
from app.tracing import make_client
from evals.common import ENV_FILE, averages, leaks_in, same_inputs
from scripts.smoke import CannotStart, Spring, check_spring_uses_local_db, wait_until

DATASET_VERSION = 1                             # 1: 재생성 요청 8개
DATASET = f"nansogong-coupon-v{DATASET_VERSION}"
PRECHECK = "PRECHECK"

# 사장님 재생성 요청 (300자 안). 검증에 걸리기 쉬운 요청(할인 크게 · 기간 늘리기)도 넣어 걸렸을 때 스스로 고치는지 본다
EXAMPLES = [
    {"name": "weekend-afternoon", "request": "주말 오후로 바꾸고 할인은 조금 줄여 주세요"},          # 계약 예시
    {"name": "dessert", "request": "디저트 메뉴로 바꿔 주세요"},
    {"name": "bigger-discount", "request": "할인을 더 크게 해 주세요"},
    {"name": "weekday-morning", "request": "평일 오전 시간대로 바꿔 주세요"},
    {"name": "half-quantity", "request": "발행 수량을 절반으로 줄여 주세요"},
    {"name": "next-month", "request": "기간을 다음 달 한 달로 늘려 주세요"},
    {"name": "best-seller-only", "request": "가장 많이 팔리는 메뉴 하나에만 적용해 주세요"},
    {"name": "rate-10", "request": "10% 정률 할인으로 바꿔 주세요"},
]


# ---------- 결과 요약 (대상 함수의 출력) ----------


def summarize(job: dict, suggestion: dict | None) -> dict:
    """끝난 작업 + 저장된 제안 → 채점에 쓰는 값. 조건 · 근거 글은 넣지 않는다 (코드 · 횟수만)."""
    if suggestion is None:                      # 저장 없이 끝남 (예: GENERATION_FAILED · 시간 초과)
        return {"jobStatus": job.get("status"), "errorCode": job.get("errorCode"), "suggestionId": None,
                "status": None, "stage": None, "revisions": None, "issueCodes": []}
    evidence = suggestion.get("evidence") or {}
    return {
        "jobStatus": job.get("status"),
        "errorCode": job.get("errorCode"),
        "suggestionId": suggestion["suggestionId"],
        "status": suggestion.get("status"),
        "stage": evidence.get("stage"),
        "revisions": evidence.get("revisions") or 0,
        "issueCodes": sorted({issue.get("code") for issue in evidence.get("issues") or [] if issue.get("code")}),
    }


def run_job(spring: Spring, start: Callable[[], dict], timeout: float,
            wait: Callable[..., dict | None] = wait_until) -> dict:
    """작업 하나를 시작하고 끝날 때까지 기다린 뒤 요약한다."""
    job_id = start()["jobId"]
    done = wait(lambda: spring.job(job_id), timeout)
    if done is None:
        return {"jobStatus": "TIMEOUT", "errorCode": None, "suggestionId": None,
                "status": None, "stage": None, "revisions": None, "issueCodes": []}
    suggestion_id = done.get("suggestionId")
    suggestion = spring.store_get(f"/agent/suggestions/{suggestion_id}") if suggestion_id else None
    return summarize(done, suggestion)


def make_target(spring: Spring, timeout: float, wait: Callable[..., dict | None] = wait_until):
    """입력 하나 → 처음 추천 → 재생성 → {initial, regenerated}. 처음 추천에 제안이 없거나 사전 점검이면 재생성하지 않는다."""

    def target(inputs: dict) -> dict:
        initial = run_job(spring, lambda: spring.store_post("/coupons/suggestion-jobs"), timeout, wait)
        if initial["suggestionId"] is None or initial["stage"] == PRECHECK:
            return {"initial": initial, "regenerated": None}
        regenerated = run_job(
            spring,
            lambda: spring.store_post(f"/coupons/suggestions/{initial['suggestionId']}/regenerations",
                                      {"request": inputs["request"]}),
            timeout, wait,
        )
        return {"initial": initial, "regenerated": regenerated}

    return target


# ---------- 채점 ----------
# 대상 함수가 예외로 끝난 실행(409 · 연결 오류 등)은 outputs 가 비어 있다. 그 실행은 실패(0)로 센다.
# 처음 추천이 사전 점검 · 저장 없음으로 끝나 재생성을 하지 않았으면 regenerated 는 None 이라 재생성 점수는 비운다(None).


def _scores(result: dict | None, empty: bool) -> dict[str, int | None]:
    if empty:
        return {"first_pass": 0, "revisions": None, "success": 0}
    if result is None or result["stage"] == PRECHECK:
        return {"first_pass": None, "revisions": None, "success": None}
    passed = result["status"] == "PENDING"
    checked = result["status"] in ("PENDING", "NEEDS_FIX")     # 모델이 만든 조건이 Spring 검증까지 갔다
    return {
        "first_pass": int(passed and result["revisions"] == 0),
        "revisions": result["revisions"] if checked else None,
        "success": int(passed),
    }


def regenerated_scores(outputs: dict) -> list[dict]:
    """재생성 결과 (이 평가의 주 지표): first_pass · revisions · success."""
    scores = _scores(outputs.get("regenerated"), empty=not outputs)
    return [{"key": key, "score": score} for key, score in scores.items()]


def initial_scores(outputs: dict) -> list[dict]:
    """처음 추천 결과: initial_first_pass · initial_revisions · initial_success."""
    scores = _scores(outputs.get("initial"), empty=not outputs)
    return [{"key": f"initial_{key}", "score": score} for key, score in scores.items()]


def regenerated_evaluator(outputs: dict) -> dict:
    return {"results": regenerated_scores(outputs)}


def initial_evaluator(outputs: dict) -> dict:
    return {"results": initial_scores(outputs)}


EVALUATORS = [regenerated_evaluator, initial_evaluator]


def issue_code_counts(outputs_list: list[dict]) -> Counter:
    """검증 실패로 보류된 결과의 사유 코드 수 (처음 추천 · 재생성 모두). 다시 쓰기 원인을 볼 때 쓴다."""
    counts = Counter()
    for outputs in outputs_list:
        for result in (outputs.get("initial"), outputs.get("regenerated")):
            if result and result["status"] == "NEEDS_FIX" and result["stage"] != PRECHECK:
                counts.update(result["issueCodes"])
    return counts


def precheck_count(outputs_list: list[dict]) -> int:
    return sum(1 for outputs in outputs_list if (outputs.get("initial") or {}).get("stage") == PRECHECK)


# ---------- 실행 ----------


def main() -> int:
    parser = argparse.ArgumentParser(description="쿠폰 제안 품질 평가 (실제 Spring · 실제 모델, 과금)")
    parser.add_argument("--repetitions", type=int, default=3, help="입력마다 몇 번 돌릴지 (모델 답이 매번 달라서)")
    parser.add_argument("--spring-url", default="http://localhost:8080")
    parser.add_argument("--timeout", type=float, default=300, help="작업 하나를 기다리는 초 (기본 300)")
    parser.add_argument("--env-file", type=Path, default=ENV_FILE, help="읽을 .env (기본: 저장소 루트의 .env)")
    args = parser.parse_args()
    if args.repetitions < 1:
        parser.error("--repetitions 는 1 이상")

    settings = Settings(_env_file=args.env_file)
    login_id, password = os.environ.get("SMOKE_LOGIN_ID"), os.environ.get("SMOKE_PASSWORD")
    leaks = leaks_in(EXAMPLES)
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
    if not client.has_dataset(dataset_name=DATASET):
        client.create_dataset(DATASET, description="쿠폰 제안 평가 입력 (사장님 재생성 요청, #472)")
    remote = [example.inputs for example in client.list_examples(dataset_name=DATASET)]
    if remote and not same_inputs(remote, EXAMPLES):
        print(f"LangSmith 데이터셋 {DATASET} 의 입력이 EXAMPLES 와 다릅니다. DATASET_VERSION 을 올리세요")
        return 2
    if not remote:
        client.create_examples(dataset_name=DATASET,
                               examples=[{"inputs": example, "metadata": {"name": example["name"]}} for example in EXAMPLES])

    try:
        results = client.evaluate(
            make_target(spring, args.timeout),
            data=DATASET,
            evaluators=EVALUATORS,
            experiment_prefix="coupon",
            metadata={"model": settings.model_name(), "graphVersion": GRAPH_VERSION, "dataset": DATASET},
            num_repetitions=args.repetitions,
            max_concurrency=0,                  # 하나씩 (같은 매장 쿠폰 작업이 겹치면 409)
        )
        rows = list(results)
    except httpx.HTTPError as error:
        print(f"Spring 호출이 실패했습니다: {type(error).__name__}")
        return 2
    if not rows:
        print("평가한 실행이 없습니다. 통과가 아닙니다 (데이터셋 내용을 확인하세요)")
        return 2

    outputs_list = [row["run"].outputs or {} for row in rows]
    print(f"모델 {settings.model_name()} · {GRAPH_VERSION} · 매장 {spring.store_id} · 실행 {len(rows)}개")
    for key, value in averages(rows).items():
        print(f"  {key}: {value:.2f}")
    failed = sum(1 for outputs in outputs_list if not outputs)
    if failed:
        print(f"  오류로 끝난 실행: {failed}개 (LangSmith 에서 실행의 오류를 확인하세요)")
    prechecked = precheck_count(outputs_list)
    if prechecked:
        print(f"  사전 점검 보류: {prechecked}개 (점수에서 뺌. 매장 쿠폰 설정 · 목표 · 예산을 확인하세요)")
    codes = issue_code_counts(outputs_list)
    if codes:
        print("  검증 실패 사유: " + ", ".join(f"{code} {count}" for code, count in codes.most_common()))
    print(f"실험 {results.experiment_name}: {results.url or 'LangSmith → Datasets & Experiments'}")
    return 0


if __name__ == "__main__":
    sys.exit(main())
