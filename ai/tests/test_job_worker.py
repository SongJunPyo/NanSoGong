"""워커 흐름 (실제 Postgres 등록부 · 체크포인트 + 가짜 Spring · 가짜 LLM, 실제 모델 호출 없음)."""

import pytest

from app.clients.spring import SpringRejected
from app.graphs.coupon import ConditionGenerationError
from app.graphs.menu_improve import ImproveGenerationError
from app.graphs.sales_analysis import MAX_REVISIONS
from app.jobs.handlers import (
    CouponSuggestHandler,
    HomeAnalysisHandler,
    JobStart,
    MenuImproveSuggestHandler,
    NewMenuSuggestHandler,
    PurchaseSuggestHandler,
    RecipeDraftHandler,
    SalesAnalysisHandler,
    ScopedHandlers,
)
from app.jobs.worker import LEASE, MAX_ATTEMPTS, Worker, checkpoint_thread_id
from app.models.job import JobAccept, JobErrorCode, JobStatus, JobType, ReportStatus
from app.models.new_menu import FocusCheck, TrendKeywords
from tests import coupon_fakes, home_analysis_fakes, menu_improve_fakes, purchase_item_fakes, sales_analysis_fakes
from tests.conftest import expire_lease
from tests.fakes import BAD_DRAFT, CONTEXT, GOOD_DRAFT, INVALID, NEW_MENU_DRAFT, VALID, FakeSpring, FakeWriter
from tests.test_new_menu_graph import ENOUGH_CONTEXT


class WorkerCrash(BaseException):
    """프로세스가 죽은 것처럼 워커의 오류 처리를 건너뛰고 빠져나간다 (재시도 처리가 아니라 중단)."""


def accept(registry, job_id=1):
    registry.accept(
        JobAccept(job_id=job_id, job_type=JobType.RECIPE_DRAFT, workflow_key=f"MENU:{job_id}", input={"menuName": "딸기라떼"})
    )


def make_worker(registry, checkpointer, spring, writer, owner="worker-a") -> Worker:
    handlers = {JobType.RECIPE_DRAFT: RecipeDraftHandler(spring, writer)}
    return Worker(registry, handlers, spring, checkpointer, owner)


def sent(spring):
    return [(r.seq, r.step, r.status) for _, r in spring.reports]


# ---------- 흐름 ----------


def test_job_runs_to_saved_suggestion_and_reports_each_step(registry, checkpointer):
    accept(registry)
    spring = FakeSpring([VALID])
    worker = make_worker(registry, checkpointer, spring, FakeWriter([GOOD_DRAFT]))

    assert worker.run_once() is True

    job = registry.get(1)
    assert job.status == JobStatus.SUCCEEDED and job.attempts == 1
    assert sent(spring) == [
        (1, "LOAD_CONTEXT", ReportStatus.RUNNING),
        (2, "GENERATE_DRAFT", ReportStatus.RUNNING),
        (3, "VALIDATE", ReportStatus.RUNNING),
        (4, "SAVE", ReportStatus.RUNNING),
        (5, "SAVE", ReportStatus.SUCCEEDED),
    ]
    assert spring.reports[-1][1].suggestion_id == 500
    assert {job_id for job_id, _ in spring.reports} == {1}
    assert registry.unsent_reports() == []                     # 모두 보냈다


def test_validation_failure_ends_job_as_failed_without_saving(registry, checkpointer):
    accept(registry)
    spring = FakeSpring([INVALID, INVALID, INVALID])
    worker = make_worker(registry, checkpointer, spring, FakeWriter([BAD_DRAFT] * 3))

    worker.run_once()

    job = registry.get(1)
    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.VALIDATION_FAILED
    assert spring.saved == []
    last = spring.reports[-1][1]
    assert (last.status, last.error_code) == (ReportStatus.FAILED, "VALIDATION_FAILED")


def run_new_menu_job(registry, checkpointer, spring, writer, job_input=None):
    """신메뉴 추천 작업을 접수 → 워커 한 번 실행."""
    registry.accept(
        JobAccept(job_id=1, job_type=JobType.NEW_MENU_SUGGEST, workflow_key="NEW_MENU:1",
                  input={"focus": "겨울 음료"} if job_input is None else job_input)
    )
    handlers = {JobType.NEW_MENU_SUGGEST: NewMenuSuggestHandler(spring, writer)}
    Worker(registry, handlers, spring, checkpointer, "worker-a").run_once()
    return registry.get(1)


def test_new_menu_job_saves_suggestion(registry, checkpointer):
    spring = FakeSpring([VALID], context=ENOUGH_CONTEXT)
    writer = FakeWriter([NEW_MENU_DRAFT])

    job = run_new_menu_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.SUCCEEDED
    assert writer.focuses == ["겨울 음료"]                        # 작업 입력 focus 가 AI 작성까지 전달된다
    assert spring.saved[0].title == "신메뉴 추천: 딸기라떼"        # menu_name 없이 시작한 신메뉴 모드
    assert spring.reports[-1][1].suggestion_id == 500


def test_new_menu_job_without_enough_items_fails_once_without_retry(registry, checkpointer):
    spring = FakeSpring([], context=CONTEXT)                     # 품목 2개
    writer = FakeWriter([])

    job = run_new_menu_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.INSUFFICIENT_DATA
    assert job.attempts == 1                                     # 오류 재시도가 아니라 바로 실패로 끝난다
    assert spring.saved == [] and writer.feedbacks == []
    last = spring.reports[-1][1]
    assert (last.status, last.error_code) == (ReportStatus.FAILED, "INSUFFICIENT_DATA")


@pytest.mark.parametrize(
    ("check", "code"),
    [(FocusCheck.OFF_TOPIC, JobErrorCode.FOCUS_OFF_TOPIC), (FocusCheck.UNKNOWN_ITEM, JobErrorCode.FOCUS_UNKNOWN_ITEM)],
)
def test_new_menu_job_with_unusable_focus_fails_once_without_retry(registry, checkpointer, check, code):
    spring = FakeSpring([], context=ENOUGH_CONTEXT)
    writer = FakeWriter([], keywords=TrendKeywords(keywords=["뱅쇼"], focus_check=check, unknown_terms=["산타 카리나"]))

    # 알 수 없는 단어는 사장님 조건에 적힌 것만 센다
    job = run_new_menu_job(registry, checkpointer, spring, writer, {"focus": "산타 카리나로 겨울 음료"})

    assert job.status == JobStatus.FAILED and job.error_code == code
    assert job.attempts == 1                                     # 다시 해도 같은 판단이라 재시도하지 않는다
    assert spring.saved == [] and writer.feedbacks == []
    last = spring.reports[-1][1]
    assert (last.status, last.error_code) == (ReportStatus.FAILED, code.value)


def test_new_menu_job_fails_once_when_selected_item_is_no_longer_in_use(registry, checkpointer):
    # PR #484 리뷰: 고른 재료(99)가 추천 중 사용 중지돼 맥락에 없으면 LLM 을 부르지 않고 바로 실패로 끝낸다
    spring = FakeSpring([], context=ENOUGH_CONTEXT)
    writer = FakeWriter([])

    job = run_new_menu_job(registry, checkpointer, spring, writer,
                           {"direction": "STOCK", "menuGroup": "DRINK", "itemIds": [1, 99]})

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SELECTED_ITEM_UNAVAILABLE
    assert job.attempts == 1                                     # 다시 해도 같은 결과라 재시도하지 않는다
    assert writer.keyword_calls == 0 and writer.feedbacks == []  # LLM 을 부르지 않는다 (비용)
    assert spring.saved == []
    last = spring.reports[-1][1]
    assert (last.status, last.error_code) == (ReportStatus.FAILED, "SELECTED_ITEM_UNAVAILABLE")


def test_new_menu_job_fails_once_when_selected_items_cannot_make_one_menu(registry, checkpointer):
    spring = FakeSpring([], context=ENOUGH_CONTEXT)
    writer = FakeWriter([NEW_MENU_DRAFT.model_copy(update={"selected_items_fit": False})])

    job = run_new_menu_job(registry, checkpointer, spring, writer,
                           {"direction": "STOCK", "menuGroup": "DRINK", "itemIds": [1, 2]})

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SELECTED_ITEMS_MISMATCH
    assert job.attempts == 1 and spring.saved == []
    assert spring.reports[-1][1].error_code == "SELECTED_ITEMS_MISMATCH"


def run_coupon_job(registry, checkpointer, spring, writer):
    """쿠폰 제안 작업을 접수(입력은 빈 객체) → 워커 한 번 실행."""
    registry.accept(JobAccept(job_id=1, job_type=JobType.COUPON_SUGGEST, workflow_key="coupon:store:1:0", input={}))
    handlers = {JobType.COUPON_SUGGEST: CouponSuggestHandler(spring, writer)}
    Worker(registry, handlers, spring, checkpointer, "worker-a").run_once()
    return registry.get(1)


def test_coupon_job_saves_pending_suggestion(registry, checkpointer):
    spring = coupon_fakes.FakeSpring([coupon_fakes.VALID])

    job = run_coupon_job(registry, checkpointer, spring, coupon_fakes.FakeWriter([coupon_fakes.CONDITION]))

    assert job.status == JobStatus.SUCCEEDED
    assert spring.saved[0].status == "PENDING" and spring.saved[0].workflow_key == "coupon:store:1:0"
    assert sent(spring) == [
        (1, "LOAD_CONTEXT", ReportStatus.RUNNING),
        (2, "GENERATE_CONDITION", ReportStatus.RUNNING),
        (3, "VALIDATE", ReportStatus.RUNNING),
        (4, "SAVE", ReportStatus.RUNNING),
        (5, "SAVE", ReportStatus.SUCCEEDED),
    ]
    assert spring.reports[-1][1].suggestion_id == 500


def test_held_coupon_is_saved_as_needs_fix_and_job_succeeds(registry, checkpointer):
    spring = coupon_fakes.FakeSpring([], context=coupon_fakes.BLOCKED_CONTEXT)
    writer = coupon_fakes.FakeWriter([])

    job = run_coupon_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.SUCCEEDED                     # 보류 제안도 저장됐으니 성공
    assert spring.saved[0].status == "NEEDS_FIX" and writer.calls == 0
    assert spring.reports[-1][1].suggestion_id == 500


def test_coupon_generation_failure_ends_job_as_failed_without_saving(registry, checkpointer):
    spring = coupon_fakes.FakeSpring([])
    writer = coupon_fakes.FakeWriter([ConditionGenerationError("형식 오류")])

    job = run_coupon_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.GENERATION_FAILED
    assert job.attempts == 1 and spring.saved == []              # 재시도하지 않고 바로 실패
    last = spring.reports[-1][1]
    assert (last.status, last.error_code) == (ReportStatus.FAILED, "GENERATION_FAILED")


ITEM_KEY = "purchase:store:1:item:21:0"
KEYWORD = purchase_item_fakes.KEYWORD
COFFEE = purchase_item_fakes.lookup("P-1001")                              # 지정 상품 (원두)
SOLD_OUT = purchase_item_fakes.lookup("P-1001", **purchase_item_fakes.OUT_OF_STOCK)
ALTERNATIVE = purchase_item_fakes.lookup("P-2001", name="브라질 산토스 원두 1kg", price=24500, shippingFee=2500)
ALTERNATIVE_FOUND = {KEYWORD: purchase_item_fakes.search(KEYWORD, purchase_item_fakes.summary("P-2001"))}


def purchase_worker(registry, checkpointer, spring, picker=None, owner="worker-a") -> Worker:
    handlers = {JobType.PURCHASE_SUGGEST: PurchaseSuggestHandler(spring, picker or purchase_item_fakes.FakePicker())}
    return Worker(registry, handlers, spring, checkpointer, owner)


def accept_purchase_job(registry, job_input=None):
    """발주 제안 작업 접수. 입력이 빈 객체면 품목 발주 제안, { suggestionId, baseVersion } 이면 단골 가게 "대안 탐색"."""
    registry.accept(JobAccept(job_id=1, job_type=JobType.PURCHASE_SUGGEST, workflow_key=ITEM_KEY, input=job_input or {}))


def run_purchase_job(registry, checkpointer, spring, picker=None, job_input=None):
    """발주 제안 작업을 접수 → 워커 한 번 실행."""
    accept_purchase_job(registry, job_input)
    purchase_worker(registry, checkpointer, spring, picker).run_once()
    return registry.get(1)


def test_purchase_job_saves_pending_suggestion_and_reports_each_step(registry, checkpointer):
    spring = purchase_item_fakes.FakeItemSpring({"main": {"P-1001": COFFEE}})

    job = run_purchase_job(registry, checkpointer, spring)

    assert job.status == JobStatus.SUCCEEDED and job.attempts == 1
    assert spring.saved[0].status == "PENDING" and spring.saved[0].workflow_key == ITEM_KEY
    assert [c["productRef"] for c in spring.saved[0].payload["candidates"]] == ["P-1001"]   # 지정 상품 하나가 후보다
    assert sent(spring) == [
        (1, "LOAD_CONTEXT", ReportStatus.RUNNING),
        (2, "CHECK_DESIGNATED", ReportStatus.RUNNING),
        (3, "VALIDATE", ReportStatus.RUNNING),
        (4, "REVISE", ReportStatus.RUNNING),
        (5, "SAVE", ReportStatus.RUNNING),
        (6, "SAVE", ReportStatus.SUCCEEDED),
    ]
    assert spring.reports[-1][1].suggestion_id == 700


def test_purchase_job_stopped_by_login_fails_once_without_retry(registry, checkpointer, caplog):
    products = {"main": {"P-1001": purchase_item_fakes.failed("NEEDS_AUTH", "AUTH_REQUIRED")}}

    with caplog.at_level("WARNING", logger="app.jobs.handlers"):
        job = run_purchase_job(registry, checkpointer, spring := purchase_item_fakes.FakeItemSpring(products))

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.MALL_AUTH_REQUIRED   # 화면이 쇼핑몰 다시 연결을 안내
    assert job.attempts == 1                                   # 오류 재시도가 아니라 바로 실패로 끝난다
    assert spring.calls == [("main", "P-1001")] and spring.saved == []      # 대안을 찾지 않았다 (로그인 필요는 사유가 아니다)
    assert "AUTH_REQUIRED" in caplog.text                      # 멈춘 사유(실행기 오류 코드)는 로그에 남긴다
    assert spring.reports[-1][1].error_code == "MALL_AUTH_REQUIRED"


def test_purchase_job_stopped_by_lookup_error_fails_as_lookup_failed(registry, checkpointer):
    # 조회 오류는 품절도 로그인 필요도 아니다: 후보 없음(GENERATION_FAILED)과 나눠 "잠시 뒤 다시"를 안내한다
    products = {"main": {"P-1001": purchase_item_fakes.failed("FAILED", "LOOKUP_ERROR")}}

    job = run_purchase_job(registry, checkpointer, spring := purchase_item_fakes.FakeItemSpring(products))

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.LOOKUP_FAILED
    assert job.attempts == 1 and spring.saved == []
    assert spring.reports[-1][1].error_code == "LOOKUP_FAILED"


def test_purchase_job_with_nothing_to_plan_fails_without_saving(registry, checkpointer, caplog):
    spring = purchase_item_fakes.FakeItemSpring({"main": {"P-1001": SOLD_OUT}})    # 품절이고 어느 쇼핑몰에도 검색 결과가 없다

    with caplog.at_level("WARNING", logger="app.jobs.handlers"):
        job = run_purchase_job(registry, checkpointer, spring)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.GENERATION_FAILED
    assert spring.validated == [] and spring.saved == []
    assert "OUT_OF_STOCK" in caplog.text                       # 후보가 없는 이유(지정 상품 확인 결과)는 로그에


def test_purchase_job_failing_validation_ends_as_validation_failed(registry, checkpointer):
    # 계획 전체의 문제는 고칠 수 없다
    spring = purchase_item_fakes.FakeItemSpring({"main": {"P-1001": COFFEE}}, validations=[{"issues": ["SUPPLIER_MISMATCH"]}])

    job = run_purchase_job(registry, checkpointer, spring)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.VALIDATION_FAILED
    assert job.attempts == 1 and spring.saved == []
    last = spring.reports[-1][1]
    assert (last.status, last.error_code) == (ReportStatus.FAILED, "VALIDATION_FAILED")


def test_purchase_job_resumes_without_repeating_finished_lookups(registry, checkpointer, pool):
    accept_purchase_job(registry)
    dying_spring = purchase_item_fakes.FakeItemSpring(
        {"main": {"P-1001": SOLD_OUT, "P-2001": WorkerCrash()}}, {"main": ALTERNATIVE_FOUND}
    )

    with pytest.raises(WorkerCrash):                           # 대안 후보를 다시 조회하는 도중 워커 프로세스가 죽었다
        purchase_worker(registry, checkpointer, dying_spring, purchase_item_fakes.FakePicker([["P-2001"]])).run_once()
    expire_lease(pool, 1)

    spring = purchase_item_fakes.FakeItemSpring({"main": {"P-1001": SOLD_OUT, "P-2001": ALTERNATIVE}}, {"main": ALTERNATIVE_FOUND})
    picker = purchase_item_fakes.FakePicker()
    purchase_worker(registry, checkpointer, spring, picker, owner="worker-b").run_once()

    job = registry.get(1)
    assert job.status == JobStatus.SUCCEEDED and job.attempts == 2
    assert dying_spring.calls == [("main", "P-1001"), ("main", f"검색:{KEYWORD}"), ("main", "P-2001")]
    # 끝낸 지정 상품 조회 · 검색 · 선택은 다시 하지 않고, 죽은 조회부터 이어서 한다
    assert spring.calls == [("main", "P-2001"), ("mall-b", f"검색:{KEYWORD}")] and picker.asked == []
    assert len(spring.saved) == 1
    [candidate] = spring.validated[0].candidates
    assert candidate.product_ref == "P-2001" and candidate.alternative.reason == "OUT_OF_STOCK"   # 죽기 전 확인 결과가 계획에 있다


def test_purchase_job_with_alternatives_input_searches_partner_malls_only(registry, checkpointer):
    # 단골 가게 "대안 탐색": 지정 상품 조회 없이 제휴몰에서만 찾는다
    manual = {"supplierId": 9, "name": "동네상회", "orderChannel": "MANUAL", "leadTimeDays": None}
    spring = purchase_item_fakes.FakeItemSpring(
        {"mall-b": {"P-2001": ALTERNATIVE}}, {"mall-b": ALTERNATIVE_FOUND}, context=purchase_item_fakes.context(supplier=manual),
    )

    job = run_purchase_job(
        registry, checkpointer, spring, purchase_item_fakes.FakePicker([["P-2001"]]),
        job_input={"suggestionId": 140, "baseVersion": 1},
    )

    assert job.status == JobStatus.SUCCEEDED
    assert spring.calls == [("mall-b", f"검색:{KEYWORD}"), ("mall-b", "P-2001")]
    assert spring.saved[0].payload["designated"] == {"supplierId": 9, "productRef": None, "outcome": "MANUAL_SUPPLIER"}


@pytest.mark.parametrize("job_input", [{"suggestionId": 140}, {"baseVersion": 1}])
def test_purchase_handler_does_not_guess_from_half_alternatives_input(job_input):
    handler = PurchaseSuggestHandler(purchase_item_fakes.FakeItemSpring(), purchase_item_fakes.FakePicker())

    with pytest.raises(ValueError):                            # 접수가 이미 걸러 준다. 그래도 오면 짐작해서 돌리지 않는다
        handler.initial_state(JobStart(job_id=1, workflow_key=ITEM_KEY, input=job_input))


def run_menu_improve_job(registry, checkpointer, spring, writer):
    """메뉴 개선 추천 작업을 접수(입력은 menuId) → 워커 한 번 실행."""
    registry.accept(
        JobAccept(job_id=1, job_type=JobType.MENU_IMPROVE_SUGGEST, workflow_key="menu-improve:menu:10", input={"menuId": 10})
    )
    handlers = {JobType.MENU_IMPROVE_SUGGEST: MenuImproveSuggestHandler(spring, writer)}
    Worker(registry, handlers, spring, checkpointer, "worker-a").run_once()
    return registry.get(1)


def test_menu_improve_job_saves_suggestion_and_reports_each_step(registry, checkpointer):
    spring = menu_improve_fakes.FakeSpring()

    job = run_menu_improve_job(registry, checkpointer, spring, menu_improve_fakes.FakeWriter([menu_improve_fakes.DRAFT]))

    assert job.status == JobStatus.SUCCEEDED
    saved = spring.saved[0]
    assert (saved.workflow_key, saved.payload["menuId"]) == ("menu-improve:menu:10", 10)   # 작업 입력의 menuId
    assert sent(spring) == [
        (1, "LOAD_CONTEXT", ReportStatus.RUNNING),
        (2, "GENERATE", ReportStatus.RUNNING),
        (3, "CHECK_NAME", ReportStatus.RUNNING),
        (4, "SAVE", ReportStatus.RUNNING),
        (5, "SAVE", ReportStatus.SUCCEEDED),
    ]
    assert spring.reports[-1][1].suggestion_id == 500


def test_menu_improve_generation_failure_ends_job_as_failed_without_saving(registry, checkpointer):
    spring = menu_improve_fakes.FakeSpring()
    writer = menu_improve_fakes.FakeWriter([ImproveGenerationError("깨진 JSON")])

    job = run_menu_improve_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.GENERATION_FAILED
    assert job.attempts == 1 and spring.saved == []                  # 재시도(LLM 재호출) 없이 끝난다
    last = spring.reports[-1][1]
    assert (last.step, last.status, last.error_code) == ("GENERATE", ReportStatus.FAILED, "GENERATION_FAILED")


def test_menu_improve_context_409_ends_job_as_spring_rejected(registry, checkpointer):
    # 작업을 시작한 뒤 원가를 계산할 수 없게 됨 (레시피 · 단가가 지워짐). 화면에 실패 안내를 띄우지 않는다 (#137)
    spring = menu_improve_fakes.FakeSpring(SpringRejected("GET .../menu-improve-context → 409"))
    writer = menu_improve_fakes.FakeWriter([])

    job = run_menu_improve_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SPRING_REJECTED
    assert job.attempts == 1 and writer.rejected_names == []          # LLM 을 부르지 않는다
    assert spring.saved == []


def run_sales_analysis_job(registry, checkpointer, spring, writer, stage=None):
    """매출 AI 분석 작업을 접수(입력은 계약 예시) → 워커 한 번 실행."""
    job_input = sales_analysis_fakes.load("job.input.json")
    if stage:
        job_input["stage"] = stage
    if stage == "ACTIONS":
        job_input.update(actionTypes=["MENU"], diagnosisJobId=42)
    registry.accept(
        JobAccept(job_id=1, job_type=JobType.OPERATIONS_ANALYSIS, workflow_key="sales-analysis:20261101-20261130", input=job_input)
    )
    handlers = {JobType.OPERATIONS_ANALYSIS: SalesAnalysisHandler(spring, writer)}
    Worker(registry, handlers, spring, checkpointer, "worker-a").run_once()
    return registry.get(1)


def test_sales_analysis_job_saves_result_and_reports_each_step(registry, checkpointer):
    spring = sales_analysis_fakes.FakeSpring()
    writer = sales_analysis_fakes.FakeWriter([sales_analysis_fakes.GOOD])

    job = run_sales_analysis_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.SUCCEEDED
    saved = spring.results[0].model_dump(mode="json")
    assert saved["period"] == {"from": "2026-11-01", "to": "2026-11-30"}      # 작업 입력의 기간
    assert saved["comparePeriod"] == {"from": "2026-10-01", "to": "2026-10-31"}
    assert sent(spring) == [
        (1, "LOAD_CONTEXT", ReportStatus.RUNNING),
        (2, "GENERATE", ReportStatus.RUNNING),
        (3, "CHECK", ReportStatus.RUNNING),
        (4, "SAVE", ReportStatus.RUNNING),
        (5, "SAVE", ReportStatus.SUCCEEDED),
    ]
    assert spring.reports[-1][1].suggestion_id is None                # 분석은 제안을 만들지 않는다 (결과는 ai_job.result)


def test_sales_analysis_with_unknown_numbers_ends_job_as_failed_without_saving(registry, checkpointer):
    spring = sales_analysis_fakes.FakeSpring()
    writer = sales_analysis_fakes.FakeWriter([sales_analysis_fakes.BAD_NUMBER] * (MAX_REVISIONS + 1))

    job = run_sales_analysis_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.VALIDATION_FAILED
    assert job.attempts == 1 and spring.results == []                 # 작업을 다시 받지 않고 끝낸다
    last = spring.reports[-1][1]
    assert (last.step, last.status, last.error_code) == ("CHECK", ReportStatus.FAILED, "VALIDATION_FAILED")


@pytest.mark.parametrize("status", [404, 409])
@pytest.mark.parametrize("stage", [None, "DIAGNOSIS"])
def test_sales_analysis_context_refusal_ends_job_as_spring_rejected(registry, checkpointer, status, stage):
    # 없는 작업(404) · 진행 중인 매출 분석 작업이 아님(409)
    spring = sales_analysis_fakes.FakeSpring(SpringRejected(f"GET .../sales-analysis-context → {status}"))
    writer = sales_analysis_fakes.FakeWriter([])

    job = run_sales_analysis_job(registry, checkpointer, spring, writer, stage)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SPRING_REJECTED
    assert job.attempts == 1 and writer.calls == []                   # LLM 을 부르지 않는다
    assert spring.results == []


def run_home_analysis_job(registry, checkpointer, spring, writer):
    """홈 AI 운영 분석 작업을 접수(입력은 계약 예시) → 워커 한 번 실행. 워커에는 실제처럼 scope 묶음을 넘긴다."""
    registry.accept(
        JobAccept(
            job_id=1, job_type=JobType.OPERATIONS_ANALYSIS, workflow_key="home-analysis:20261202",
            input=home_analysis_fakes.load("job.input.json"),
        )
    )
    # 매출 쪽은 불리면 안 된다: 가짜 작성기에 결과가 없어 부르면 바로 오류가 난다
    sales = SalesAnalysisHandler(sales_analysis_fakes.FakeSpring(), sales_analysis_fakes.FakeWriter([]))
    handlers = {JobType.OPERATIONS_ANALYSIS: ScopedHandlers({"SALES": sales, "HOME": HomeAnalysisHandler(spring, writer)})}
    Worker(registry, handlers, spring, checkpointer, "worker-a").run_once()
    return registry.get(1)


def test_home_analysis_job_saves_result_and_reports_each_step(registry, checkpointer):
    spring = home_analysis_fakes.FakeSpring()
    writer = home_analysis_fakes.FakeWriter([home_analysis_fakes.GOOD])

    job = run_home_analysis_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.SUCCEEDED
    assert spring.results[0].model_dump(mode="json") == home_analysis_fakes.load("result.request.json")
    assert sent(spring) == [
        (1, "LOAD_CONTEXT", ReportStatus.RUNNING),
        (2, "GENERATE", ReportStatus.RUNNING),
        (3, "CHECK", ReportStatus.RUNNING),
        (4, "SAVE", ReportStatus.RUNNING),
        (5, "SAVE", ReportStatus.SUCCEEDED),
    ]
    assert spring.reports[-1][1].suggestion_id is None                # 분석은 제안을 만들지 않는다 (결과는 ai_job.result)


def test_sales_analysis_job_goes_to_the_sales_handler_of_the_scoped_handlers(registry, checkpointer):
    # 같은 작업 종류(OPERATIONS_ANALYSIS)여도 입력의 scope 가 SALES 면 매출 그래프로 간다
    sales_spring = sales_analysis_fakes.FakeSpring()
    home_spring, home_writer = home_analysis_fakes.FakeSpring(), home_analysis_fakes.FakeWriter([])
    registry.accept(
        JobAccept(
            job_id=1, job_type=JobType.OPERATIONS_ANALYSIS, workflow_key="sales-analysis:20261101-20261130",
            input=sales_analysis_fakes.load("job.input.json"),
        )
    )
    handlers = {
        JobType.OPERATIONS_ANALYSIS: ScopedHandlers({
            "SALES": SalesAnalysisHandler(sales_spring, sales_analysis_fakes.FakeWriter([sales_analysis_fakes.GOOD])),
            "HOME": HomeAnalysisHandler(home_spring, home_writer),
        })
    }

    Worker(registry, handlers, sales_spring, checkpointer, "worker-a").run_once()

    assert registry.get(1).status == JobStatus.SUCCEEDED
    assert len(sales_spring.results) == 1
    assert home_spring.context_calls == 0 and home_writer.calls == []  # 홈 쪽은 부르지 않는다


def test_home_analysis_with_unknown_numbers_ends_job_as_failed_without_saving(registry, checkpointer):
    spring = home_analysis_fakes.FakeSpring()
    writer = home_analysis_fakes.FakeWriter([home_analysis_fakes.BAD_NUMBER] * (MAX_REVISIONS + 1))

    job = run_home_analysis_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.VALIDATION_FAILED
    assert job.attempts == 1 and spring.results == []                 # 작업을 다시 받지 않고 끝낸다
    last = spring.reports[-1][1]
    assert (last.step, last.status, last.error_code) == ("CHECK", ReportStatus.FAILED, "VALIDATION_FAILED")


@pytest.mark.parametrize("status", [404, 409])
def test_home_analysis_context_refusal_ends_job_as_spring_rejected(registry, checkpointer, status):
    # 없는 작업(404) · 진행 중인 홈 분석 작업이 아님(409)
    spring = home_analysis_fakes.FakeSpring(SpringRejected(f"GET .../home-analysis-context → {status}"))
    writer = home_analysis_fakes.FakeWriter([])

    job = run_home_analysis_job(registry, checkpointer, spring, writer)

    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SPRING_REJECTED
    assert job.attempts == 1 and writer.calls == []                   # LLM 을 부르지 않는다
    assert spring.results == []


def test_nothing_to_do_returns_false(registry, checkpointer):
    worker = make_worker(registry, checkpointer, FakeSpring([]), FakeWriter([]))

    assert worker.run_once() is False


def test_same_job_accepted_twice_runs_once(registry, checkpointer):
    accept(registry)
    accept(registry)                                           # Spring 재시도로 같은 접수가 두 번 옴
    spring = FakeSpring([VALID])
    writer = FakeWriter([GOOD_DRAFT])
    worker = make_worker(registry, checkpointer, spring, writer)

    assert worker.run_once() is True
    assert worker.run_once() is False

    assert len(spring.saved) == 1 and len(writer.feedbacks) == 1


# ---------- 오류 · 재시작 ----------


def test_error_is_retried_from_the_failed_step(registry, checkpointer, pool):
    accept(registry)
    spring = FakeSpring([ConnectionError("Spring 503"), VALID])
    writer = FakeWriter([GOOD_DRAFT])
    worker = make_worker(registry, checkpointer, spring, writer)

    worker.run_once()
    job = registry.get(1)
    assert job.status == JobStatus.RUNNING                     # 실패로 끝내지 않고 재시도 대기
    assert worker.run_once() is False                          # 재시도 간격 전에는 다시 받지 않는다

    expire_lease(pool, 1)                                      # 재시도 간격이 지났다
    worker.run_once()

    job = registry.get(1)
    assert job.status == JobStatus.SUCCEEDED and job.attempts == 2
    assert len(writer.feedbacks) == 1                          # 초안(LLM)은 다시 만들지 않고 검증부터 이어 갔다
    assert len(spring.saved) == 1


def test_spring_rejection_ends_job_without_retry(registry, checkpointer):
    accept(registry)
    spring = FakeSpring([SpringRejected("409 끝난 작업")])
    writer = FakeWriter([GOOD_DRAFT])
    worker = make_worker(registry, checkpointer, spring, writer)

    worker.run_once()

    job = registry.get(1)
    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SPRING_REJECTED
    assert job.attempts == 1                                   # 다시 받지 않았다
    assert spring.saved == []


def test_repeated_errors_end_job_after_max_attempts(registry, checkpointer, pool):
    accept(registry)
    spring = FakeSpring([ConnectionError("Spring 503")] * MAX_ATTEMPTS)
    worker = make_worker(registry, checkpointer, spring, FakeWriter([GOOD_DRAFT]))

    for _ in range(MAX_ATTEMPTS):
        worker.run_once()
        expire_lease(pool, 1)

    job = registry.get(1)
    assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.RETRY_EXHAUSTED
    last = spring.reports[-1][1]
    assert (last.status, last.step, last.error_code) == (ReportStatus.FAILED, "VALIDATE", "RETRY_EXHAUSTED")
    assert spring.saved == []


def test_job_resumes_from_checkpoint_after_worker_dies(registry, checkpointer, pool):
    accept(registry)
    writer = FakeWriter([GOOD_DRAFT])
    dying = make_worker(registry, checkpointer, FakeSpring([WorkerCrash()]), writer, owner="worker-a")

    with pytest.raises(WorkerCrash):
        dying.run_once()                                       # 검증 도중 워커 프로세스가 죽었다
    expire_lease(pool, 1)                                      # 기한이 지나 회수할 수 있게 됐다

    spring = FakeSpring([VALID])
    restarted = make_worker(registry, checkpointer, spring, writer, owner="worker-b")
    restarted.run_once()

    job = registry.get(1)
    assert job.status == JobStatus.SUCCEEDED and job.attempts == 2 and job.lease_owner == "worker-b"
    assert len(writer.feedbacks) == 1                          # 끝낸 단계(초안 생성)는 다시 하지 않았다
    assert len(spring.saved) == 1
    assert spring.reports[0][1].step == "VALIDATE"             # 이어 가는 단계부터 보고한다


def test_worker_dying_after_graph_end_does_not_save_twice(registry, checkpointer, pool):
    accept(registry)
    spring = FakeSpring([VALID])
    writer = FakeWriter([GOOD_DRAFT])                          # 초안은 한 번 분량만 준비
    registry.claim("worker-a", LEASE, MAX_ATTEMPTS)
    # worker-a 가 그래프를 끝까지 돌리고(제안 저장까지) 등록부에 끝 표시를 하기 직전에 죽었다
    handler = RecipeDraftHandler(spring, writer)
    handler.build_graph(checkpointer).invoke(
        handler.initial_state(JobStart(1, "MENU:1", {"menuName": "딸기라떼"})), {"configurable": {"thread_id": "1"}}
    )
    expire_lease(pool, 1)

    make_worker(registry, checkpointer, spring, writer, owner="worker-b").run_once()

    job = registry.get(1)
    assert job.status == JobStatus.SUCCEEDED
    assert spring.reports[-1][1].suggestion_id == 500          # 체크포인트에 남은 결과로 끝낸다
    assert len(spring.saved) == 1 and len(writer.feedbacks) == 1   # 저장 · LLM 을 다시 하지 않았다


def test_cancel_during_run_stops_before_saving(registry, checkpointer):
    accept(registry)

    class CancelingSpring(FakeSpring):
        def validate_recipe(self, job_id, draft):
            registry.cancel(job_id)                            # 검증 중에 사장님이 취소함
            return super().validate_recipe(job_id, draft)

    spring = CancelingSpring([VALID])
    worker = make_worker(registry, checkpointer, spring, FakeWriter([GOOD_DRAFT]))

    worker.run_once()

    assert registry.get(1).status == JobStatus.CANCELED
    assert spring.saved == []                                  # 다음 단계(저장)로 가지 않았다
    assert all(r.status == ReportStatus.RUNNING for _, r in spring.reports)   # 취소는 보고하지 않는다


# ---------- 보고 전송 ----------


def test_failed_report_is_resent_in_order(registry, checkpointer):
    accept(registry)
    spring = FakeSpring([VALID])
    spring.report_errors = [ConnectionError("Spring 꺼짐")] * 5    # 보고 5번 모두 전송 실패
    worker = make_worker(registry, checkpointer, spring, FakeWriter([GOOD_DRAFT]))

    worker.run_once()
    assert registry.get(1).status == JobStatus.SUCCEEDED       # 보고가 안 가도 작업은 끝난다
    assert spring.reports == []

    worker.deliver_reports()                                   # Spring 이 돌아온 뒤

    assert [seq for seq, _, _ in sent(spring)] == [1, 2, 3, 4, 5]   # 빠짐없이 순서대로


def test_rejected_report_is_not_resent(registry, checkpointer):
    accept(registry)
    spring = FakeSpring([VALID])
    spring.report_errors = [SpringRejected("끝난 작업")]
    worker = make_worker(registry, checkpointer, spring, FakeWriter([GOOD_DRAFT]))

    worker.run_once()

    assert [seq for seq, _, _ in sent(spring)] == [2, 3, 4, 5]     # 1번은 거절돼 다시 보내지 않았다
    assert registry.unsent_reports() == []


@pytest.mark.parametrize("stage,expected", [(None, "1"), ("COMBINED", "1"),
                                           ("DIAGNOSIS", "sales-staged/1:1"), ("ACTIONS", "sales-staged/1:1")])
def test_staged_sales_checkpoints_cannot_be_resumed_by_legacy_job_id(stage, expected):
    from types import SimpleNamespace

    job = SimpleNamespace(job_id=1, job_type=JobType.OPERATIONS_ANALYSIS,
                          input={"scope": "SALES", "stage": stage})
    assert checkpoint_thread_id(job) == expected


def test_staged_worker_saves_only_in_the_versioned_checkpoint_namespace(registry, checkpointer):
    from app.models.sales_analysis import SalesAnalysisDraft
    from tests.test_sales_analysis_stages import context

    spring = sales_analysis_fakes.FakeSpring(context("DIAGNOSIS"))
    writer = sales_analysis_fakes.FakeWriter([SalesAnalysisDraft(causes=sales_analysis_fakes.GOOD.causes, actions=[])])
    job = run_sales_analysis_job(registry, checkpointer, spring, writer, "DIAGNOSIS")

    assert job.status == JobStatus.SUCCEEDED
    graph = SalesAnalysisHandler(spring, writer).build_graph(checkpointer)
    assert graph.get_state({"configurable": {"thread_id": "1"}}).values == {}
    assert graph.get_state({"configurable": {"thread_id": "sales-staged/1:1"}}).values["outcome"] == "SAVED"


@pytest.mark.parametrize("stage", [None, "DIAGNOSIS", "ACTIONS"])
@pytest.mark.parametrize("explicit_null", [False, True])
def test_rolled_back_spring_keeps_combined_but_refuses_staged_generation(registry, checkpointer, stage, explicit_null):
    from app.models.sales_analysis import SalesAnalysisContext

    # 실제 이전 계약처럼 workflow를 생략하거나 null로 보낸다 (가짜 COMBINED 메타데이터를 넣지 않음).
    legacy = sales_analysis_fakes.load("context.response.json")
    legacy.pop("workflow")
    if explicit_null:
        legacy["workflow"] = None
    context = SalesAnalysisContext.model_validate(legacy)
    assert context.workflow is None
    spring = sales_analysis_fakes.FakeSpring(context)
    writer = sales_analysis_fakes.FakeWriter([] if stage else [sales_analysis_fakes.GOOD])
    job = run_sales_analysis_job(registry, checkpointer, spring, writer, stage)
    if stage:
        assert job.status == JobStatus.FAILED and job.error_code == JobErrorCode.SPRING_REJECTED
        assert writer.calls == [] and spring.results == []
    else:
        assert job.status == JobStatus.SUCCEEDED
        assert len(writer.calls) == 1 and len(spring.results) == 1
