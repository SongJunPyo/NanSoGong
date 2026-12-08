"""레시피 초안 품질 평가 (#472). 실제 Spring 의 레시피 검증(단위 환산 · 원가)으로 채점해 LangSmith Experiments 에 남긴다.

    cd ai
    SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.recipe        # 입력마다 3번 (실제 모델, 과금)

- 띄우는 방법 · 안전 장치 · 채점 · 다시 쓰기 원인 집계는 evals/live.py (실제 Spring 평가 공통 틀)
- 입력 = 기존 메뉴 이름 (demo-campus 데모 메뉴). 번호는 DB 마다 다를 수 있어 이름으로 찾는다
- 통과 = 작업이 SUCCEEDED 로 끝나 제안이 저장됨 (검증을 통과한 초안만 저장된다). 고친 횟수는 제안의 generation_context.revisions,
  검증 실패(VALIDATION_FAILED)로 끝나면 한도(MAX_REVISIONS)까지 고친 것이다
- 신메뉴 추천(evals/new_menu.py)도 같은 그래프라 결과 요약 · 실패 사유 함수를 여기서 같이 쓴다
- pytest 는 tests/test_evals_recipe.py. CI 는 이 파일을 돌리지 않는다
"""

import sys

from app.graphs.recipe import GRAPH_VERSION, MAX_REVISIONS
from evals.live import LiveEval, by_name, evaluator, record_of, result, run_job, run_live_eval
from scripts.smoke import LocalDb, Spring, wait_until

DATASET_VERSION = 1                             # 1: demo-campus 기본 메뉴 7개
DATASET = f"nansogong-recipe-draft-v{DATASET_VERSION}"
# 모델 탓이 아닌 실패 (매장 자료 부족 · 고른 재료가 사용 중지됨). 점수에서 뺀다 (신메뉴)
DATA_ERRORS = frozenset({"INSUFFICIENT_DATA", "SELECTED_ITEM_UNAVAILABLE"})

EXAMPLES = [
    {"name": "americano-l", "menuName": "아메리카노(L)"},
    {"name": "cafe-latte-l", "menuName": "카페라떼(L)"},
    {"name": "iced-tea", "menuName": "아이스티"},
    {"name": "ham-cheese-toast", "menuName": "햄치즈토스트"},
    {"name": "egg-toast", "menuName": "에그토스트"},
    {"name": "croffle", "menuName": "크로플"},
    {"name": "choco-cookie", "menuName": "초코쿠키"},
]


def summarize(job: dict | None, trace_id: str | None, revisions: int | None) -> dict:
    """끝난 레시피 그래프 작업(레시피 초안 · 신메뉴) → 결과 요약 (evals/live.py result)."""
    status, code = (job or {}).get("status"), (job or {}).get("errorCode")
    passed = status == "SUCCEEDED" and (job or {}).get("suggestionId") is not None
    validation_failed = status == "FAILED" and code == "VALIDATION_FAILED"
    return result(
        job=job,
        passed=passed,
        checked=passed or validation_failed,    # 모델 초안이 Spring 검증까지 갔다
        excluded=code in DATA_ERRORS,
        revisions=MAX_REVISIONS if validation_failed else (revisions or 0),
        trace_id=trace_id,
    )


def finished(spring: Spring, db: LocalDb, start, timeout: float, wait) -> dict:
    job = run_job(spring, start, timeout, wait)
    return summarize(job, *record_of(db, job))


def make_target(spring: Spring, db: LocalDb, timeout: float, wait=wait_until):
    """입력 하나(메뉴 이름) → 레시피 초안 작업 → {result}."""
    menus = [menu for menu in spring.store_get("/menus") if menu.get("deletedAt") is None]

    def target(inputs: dict) -> dict:
        menu = by_name(menus, inputs["menuName"], "메뉴")
        return {"result": finished(spring, db, lambda: spring.store_post(f"/menus/{menu['id']}/recipe-drafts"), timeout, wait)}

    return target


def codes_of(validate_outputs: dict) -> list[str]:
    """워커 추적의 검증 단계 출력 → 실패 사유 코드. 줄마다의 reason(ok 가 아닌 줄) + 초안 전체의 reasons (신메뉴 검사 코드 포함)."""
    validation = validate_outputs.get("validation") or {}
    if validation.get("valid") is not False:
        return []
    lines = [line["reason"] for line in validation.get("lines") or [] if not line.get("ok") and line.get("reason")]
    return lines + [reason for reason in validation.get("reasons") or [] if reason]


SPEC = LiveEval(
    title="레시피 초안",
    dataset=DATASET,
    examples=EXAMPLES,
    description="레시피 초안 평가 입력 (demo-campus 메뉴 이름, #472)",
    experiment_prefix="recipe-draft",
    graph_version=GRAPH_VERSION,
    make_target=make_target,
    evaluators=[evaluator("result")],
    codes_of=codes_of,
)


if __name__ == "__main__":
    sys.exit(run_live_eval(SPEC))
