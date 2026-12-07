"""쿠폰 제안 품질 평가 (#472). 실제 Spring 의 쿠폰 조건 검증으로 채점해 LangSmith Experiments 에 남긴다.

    cd ai
    SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.coupon        # 입력마다 3번 (실제 모델, 과금)
    python -m evals.coupon --repetitions 1

- 띄우는 방법 · 안전 장치 · 채점 · 다시 쓰기 원인 집계는 evals/live.py (실제 Spring 평가 공통 틀)
- 쿠폰 조건은 Spring 검증 API 가 마진 · 판매가 · 원가 · 예산 · 기간 충돌 · 재고 충돌을 계산해 통과를 정한다
- 입력 = 사장님 재생성 요청 문장. 실행 하나: 처음 추천 작업 → 그 제안에 재생성 요청 → 두 결과를 읽는다.
  재생성하면 기준 제안은 다시 쓸 수 없어 실행마다 처음 추천부터 새로 만든다. 처음 추천도 initial_* 지표로 함께 채점한다
- 통과 = 제안이 PENDING. 사전 점검(PRECHECK) 보류는 모델을 부르지 않은 것이라 점수에서 뺀다 (매장 쿠폰 설정 · 목표 · 예산을 채운 뒤 다시)
- pytest 는 tests/test_evals_coupon.py 가 결과 요약 · 실행 흐름을 가짜 Spring 으로 확인한다. CI 는 이 파일을 돌리지 않는다
"""

import sys

from app.graphs.coupon import GRAPH_VERSION
from evals.live import LiveEval, evaluator, record_of, result, run_job, run_live_eval
from scripts.smoke import LocalDb, Spring, wait_until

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


def summarize(job: dict | None, suggestion: dict | None, trace_id: str | None, revisions: int | None) -> dict:
    """끝난 쿠폰 작업 + 저장된 제안 → 결과 요약 (evals/live.py result)."""
    status = (suggestion or {}).get("status")
    evidence = (suggestion or {}).get("evidence") or {}
    stage = evidence.get("stage")
    return result(
        job=job,
        passed=status == "PENDING",
        checked=status in ("PENDING", "NEEDS_FIX") and stage != PRECHECK,     # 모델이 만든 조건이 Spring 검증까지 갔다
        excluded=stage == PRECHECK,
        revisions=revisions if revisions is not None else evidence.get("revisions") or 0,   # DB generation_context, 없으면 근거
        trace_id=trace_id,
        status=status, stage=stage,
    )


def finished(spring: Spring, db: LocalDb, start, timeout: float, wait) -> dict:
    job = run_job(spring, start, timeout, wait)
    suggestion_id = (job or {}).get("suggestionId")
    suggestion = spring.store_get(f"/agent/suggestions/{suggestion_id}") if suggestion_id else None
    return summarize(job, suggestion, *record_of(db, job))


def make_target(spring: Spring, db: LocalDb, timeout: float, wait=wait_until):
    """입력 하나 → 처음 추천 → 재생성 → {initial, regenerated}. 처음 추천에 제안이 없거나 사전 점검이면 재생성하지 않는다."""

    def target(inputs: dict) -> dict:
        initial = finished(spring, db, lambda: spring.store_post("/coupons/suggestion-jobs"), timeout, wait)
        if initial["suggestionId"] is None or initial["stage"] == PRECHECK:
            return {"initial": initial, "regenerated": None}
        regenerated = finished(
            spring, db,
            lambda: spring.store_post(f"/coupons/suggestions/{initial['suggestionId']}/regenerations",
                                      {"request": inputs["request"]}),
            timeout, wait,
        )
        return {"initial": initial, "regenerated": regenerated}

    return target


def codes_of(validate_outputs: dict) -> list[str]:
    """워커 추적의 검증 단계 출력 → 실패 사유 코드 (Spring 검증 응답의 issues)."""
    validation = validate_outputs.get("validation") or {}
    if validation.get("valid") is not False:
        return []
    return [issue["code"] for issue in validation.get("issues") or [] if issue.get("code")]


SPEC = LiveEval(
    title="쿠폰 제안",
    dataset=DATASET,
    examples=EXAMPLES,
    description="쿠폰 제안 평가 입력 (사장님 재생성 요청, #472)",
    experiment_prefix="coupon",
    graph_version=GRAPH_VERSION,
    make_target=make_target,
    evaluators=[evaluator("regenerated"), evaluator("initial", prefix="initial_")],
    codes_of=codes_of,
)


if __name__ == "__main__":
    sys.exit(run_live_eval(SPEC))
