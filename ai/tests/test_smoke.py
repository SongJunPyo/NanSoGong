"""업무별 연동 스모크 스크립트 (#473). 판정 함수와 업무 하나의 흐름을 가짜 연결로만 확인한다 (실제 Spring · 모델 · LangSmith 를 부르지 않는다)."""

from datetime import date
from types import SimpleNamespace

import httpx
import pytest

from scripts.smoke import (
    REJECTED_EXPECTED, Case, Row, Skipped, Smoke, env_value, is_local_db_url, parse_trace_row, pick_recipe_menu,
    render_table, sales_periods, trace_ids_match, trace_result, wait_until,
)

TRACE = "11111111-aaaa-bbbb-cccc-222222222222"


# ---------- 로컬 DB 확인 ----------


@pytest.mark.parametrize(
    ("url", "local"),
    [
        ("jdbc:postgresql://postgres:5432/nansogong", True),
        ("jdbc:postgresql://10.0.0.5:5432/nansogong", False),     # 팀 공용 DB 같은 바깥 주소
        ("jdbc:postgresql://postgres-team.example.com:5432/x", False),
        ("", False),
        (None, False),                                           # 값을 못 읽었으면 통과시키지 않는다
    ],
)
def test_is_local_db_url(url, local):
    assert is_local_db_url(url) is local


def test_env_value():
    env = ["PATH=/bin", "DB_URL=jdbc:postgresql://postgres:5432/a=b", "DB_URL_EXTRA=x"]
    assert env_value(env, "DB_URL") == "jdbc:postgresql://postgres:5432/a=b"
    assert env_value(env, "JWT_SECRET") is None


# ---------- 업무 입력 고르기 ----------


def test_sales_periods_end_yesterday_and_compare_previous_week():
    assert sales_periods(date(2026, 12, 8)) == {
        "from": "2026-12-01", "to": "2026-12-07", "compareFrom": "2026-11-24", "compareTo": "2026-11-30",
    }


def test_sales_periods_cross_year():
    periods = sales_periods(date(2027, 1, 3))
    assert (periods["from"], periods["to"]) == ("2026-12-27", "2027-01-02")


def menu(menu_id, *, menu_type="MENU", has_recipe=True, deleted=None):
    return {"id": menu_id, "menuType": menu_type, "hasRecipe": has_recipe, "deletedAt": deleted}


def test_pick_recipe_menu_prefers_menu_without_recipe():
    menus = [menu(1), menu(2, menu_type="OPTION", has_recipe=False), menu(3, has_recipe=False)]
    assert pick_recipe_menu(menus)["id"] == 3


def test_pick_recipe_menu_falls_back_to_first_base_menu():
    assert pick_recipe_menu([menu(1, deleted="2026-12-01T00:00:00Z"), menu(2), menu(3)])["id"] == 2


def test_pick_recipe_menu_without_base_menu_skips():
    with pytest.raises(Skipped):
        pick_recipe_menu([menu(1, menu_type="OPTION")])


# ---------- 추적 ID ----------


@pytest.mark.parametrize(
    ("job_trace", "suggestion_id", "suggestion_trace", "match"),
    [
        (TRACE, None, None, True),          # 제안을 만들지 않는 작업 (매출 · 홈 분석)
        (TRACE, 7, TRACE, True),
        (TRACE, 7, "other", False),
        (TRACE, 7, None, False),
        (None, None, None, False),          # 작업에 추적 ID 가 없다
    ],
)
def test_trace_ids_match(job_trace, suggestion_id, suggestion_trace, match):
    assert trace_ids_match(job_trace, suggestion_id, suggestion_trace) is match


@pytest.mark.parametrize(
    ("output", "parsed"),
    [
        (f"{TRACE}|7|{TRACE}\n", (TRACE, 7, TRACE)),
        (f"{TRACE}||\n", (TRACE, None, None)),
        ("||\n", (None, None, None)),
        ("", (None, None, None)),           # 행이 없다
    ],
)
def test_parse_trace_row(output, parsed):
    assert parse_trace_row(output) == parsed


def test_trace_result_finds_root_and_counts_leaks():
    runs = [
        {"id": TRACE, "parent_run_id": None, "name": "COUPON_SUGGEST", "inputs": {"jobId": 1}},
        {"id": "child", "parent_run_id": TRACE, "name": "llm", "outputs": {"text": "연락처 010-1234-5678"}},
    ]
    assert trace_result(runs, TRACE) == (True, 1)


def test_trace_result_without_root():
    runs = [{"id": "child", "parent_run_id": TRACE, "name": "llm"}]
    assert trace_result(runs, TRACE) == (False, 0)


# ---------- 기다리기 ----------


class FakeClock:
    def __init__(self):
        self.now = 0.0

    def __call__(self):
        return self.now

    def sleep(self, seconds):
        self.now += seconds


def test_wait_until_returns_finished_view():
    views = iter([{"status": "PENDING"}, {"status": "RUNNING"}, {"status": "SUCCEEDED"}])
    clock = FakeClock()
    assert wait_until(lambda: next(views), 60, interval=3, clock=clock, sleep=clock.sleep) == {"status": "SUCCEEDED"}
    assert clock.now == 6


def test_wait_until_times_out():
    clock = FakeClock()
    assert wait_until(lambda: {"status": "RUNNING"}, 10, interval=3, clock=clock, sleep=clock.sleep) is None
    assert clock.now == 12                  # 기한을 넘긴 뒤 한 번 더 읽고 끝낸다


# ---------- 판정 · 표 ----------


def test_row_passes_only_when_all_checks_true():
    row = Row("coupon", "쿠폰 제안", status="SUCCEEDED", saved=True, trace_match=True, trace_root=True, no_leaks=True)
    assert row.passed
    row.no_leaks = None                     # 확인하지 못한 것은 통과가 아니다
    assert not row.passed


def test_rejected_row_passes_on_expected_code():
    assert Row("rejected", "실패 경로", expected=REJECTED_EXPECTED, required=(), status=REJECTED_EXPECTED).passed
    assert not Row("rejected", "실패 경로", expected=REJECTED_EXPECTED, required=(), status="FAILED · RETRY_EXHAUSTED").passed


def test_render_table_marks_verdicts():
    rows = [
        Row("coupon", "쿠폰 제안", job_id=5, status="SUCCEEDED", seconds=12.4,
            saved=True, trace_match=True, trace_root=True, no_leaks=True, trace_id=TRACE),
        Row("menu_improve", "메뉴 개선 추천", status="SKIPPED", note="메뉴 개선 후보 없음"),
        Row("recipe", "레시피 초안", job_id=6, status="GENERATION_FAILED"),
    ]
    lines = render_table(rows).splitlines()
    assert lines[2] == f"| 쿠폰 제안 | 5 | SUCCEEDED | 12 | ✅ | ✅ | ✅ | ✅ | 통과 | {TRACE} |  |"
    assert "| 건너뜀 |" in lines[3] and "메뉴 개선 후보 없음" in lines[3]
    assert "| 실패 |" in lines[4]


# ---------- 업무 하나 (가짜 Spring · DB · LangSmith) ----------


class FakeSpring:
    def __init__(self, job):
        self._job = job

    def job(self, job_id):
        return self._job


class FakeDb:
    def __init__(self, row):
        self._row = row

    def trace_ids(self, job_id):
        return self._row


class FakeLangSmith:
    def __init__(self, runs):
        self._runs = runs

    def list_runs(self, project_name, trace_id):
        return [SimpleNamespace(model_dump=lambda run=run: run) for run in self._runs]


def smoke_with(job, db_row=(TRACE, 9, TRACE), runs=None):
    runs = runs if runs is not None else [{"id": TRACE, "parent_run_id": None, "name": "COUPON_SUGGEST"}]
    return Smoke(spring=FakeSpring(job), db=FakeDb(db_row), langsmith=FakeLangSmith(runs), project="nansogong-local",
                 ai_url="http://ai", ai_token="token", timeout=5)


def case(start=None, read=None):
    return Case("coupon", "쿠폰 제안", start or (lambda spring: ({"jobId": 3}, None)), read or (lambda spring, job, extra: True))


def test_run_case_success_checks_everything():
    row = smoke_with({"jobId": 3, "status": "SUCCEEDED", "suggestionId": 9}).run_case(case())
    assert (row.job_id, row.status, row.trace_id) == (3, "SUCCEEDED", TRACE)
    assert row.passed


def test_run_case_failed_job_reports_error_code_and_skips_checks():
    row = smoke_with({"jobId": 3, "status": "FAILED", "errorCode": "GENERATION_FAILED"}).run_case(case())
    assert row.status == "GENERATION_FAILED"
    assert (row.saved, row.trace_match) == (None, None)
    assert not row.passed


def test_run_case_leak_fails():
    runs = [{"id": TRACE, "parent_run_id": None, "name": "COUPON_SUGGEST", "inputs": {"phone": "010-1234-5678"}}]
    row = smoke_with({"jobId": 3, "status": "SUCCEEDED", "suggestionId": 9}, runs=runs).run_case(case())
    assert (row.trace_root, row.no_leaks) == (True, False)
    assert "개인정보 점검" in row.note
    assert "010" not in row.note            # 값은 찍지 않는다


def test_run_case_skipped():
    def start(spring):
        raise Skipped("메뉴 개선 후보 없음")

    row = smoke_with({}).run_case(case(start=start))
    assert (row.status, row.note) == ("SKIPPED", "메뉴 개선 후보 없음")
    assert not row.passed


def test_run_case_http_error_shows_path_and_code_only():
    def start(spring):
        request = httpx.Request("POST", "http://spring/api/stores/1/coupons/suggestion-jobs")
        raise httpx.HTTPStatusError("boom", request=request, response=httpx.Response(409, request=request))

    row = smoke_with({}).run_case(case(start=start))
    assert (row.status, row.note) == ("ERROR", "POST /api/stores/1/coupons/suggestion-jobs → 409")
