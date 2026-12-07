"""업무별 연동 스모크 테스트 (#473). 실제 Spring · 실제 모델 · 실제 LangSmith 로 업무마다 작업 1건을 끝까지 돌린다.

    # 저장소 루트에서. 🚨 DB_URL 을 비워 Spring 이 로컬 postgres 컨테이너에 붙게 한다 (.env 의 DB_URL 은 팀 공용 DB)
    DB_URL= docker compose --profile ai --profile ai-worker up -d --build
    bash infra/demo-data/load.sh local

    cd ai
    SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m scripts.smoke
    python -m scripts.smoke --only coupon --only sales      # 업무 고르기 (여러 번 줄 수 있다)
    python -m scripts.smoke --out ../smoke-result.md        # 결과 표를 파일로도 저장
    python -m scripts.smoke --env-file D:/다른/폴더/.env      # 저장소 루트가 아닌 .env (worktree 등)

- 실제 모델을 부른다 (과금). pytest · CI 는 이 파일을 돌리지 않는다 (tests/test_smoke.py 가 판정 함수만 가짜로 확인한다)
- 시작 전에 Spring 컨테이너(app)의 DB_URL 이 로컬 postgres 인지 확인하고, 아니면 아무것도 하지 않고 멈춘다
- 업무마다 확인하는 것
  ① 시작 요청이 받아들여진다 ② 작업이 제한 시간 안에 SUCCEEDED 로 끝난다 ③ 결과를 조회할 수 있다
  ④ 로컬 DB 의 ai_job.langsmith_trace_id 가 있고, 결과 제안이 있으면 suggestion.langsmith_trace_id 와 같다
  ⑤ 그 ID 가 LangSmith 에 루트 실행으로 있다 ⑥ 그 추적에 개인정보 점검(scripts/check_traces) 걸린 것이 0건
- 실패 경로: Spring 에 없는 작업 번호로 Python 에 직접 쿠폰 작업을 넣어, 맥락 조회 404 → SPRING_REJECTED 로 끝나는지 본다
- 출력은 작업 번호 · 상태 · 판정 · 추적 ID 뿐이다. 모델 출력 원문 · 토큰 · 비밀번호 · 환경변수 값은 찍지 않는다
- 종료 코드: 0 = 모두 통과, 1 = 통과하지 못한 업무가 있음, 2 = 시작하지 못함 (로컬 DB 아님 · 로그인 실패 · 키 없음)
"""

import argparse
import json
import os
import random
import subprocess
import sys
import time
from collections.abc import Callable, Iterable
from dataclasses import dataclass, field
from datetime import date, datetime, timedelta
from pathlib import Path
from typing import Any
from zoneinfo import ZoneInfo

import httpx
from langsmith import Client

from app.config import Settings
from app.security import INTERNAL_TOKEN_HEADER
from scripts.check_traces import check_runs

REPO_ROOT = Path(__file__).resolve().parents[2]
ENV_FILE = REPO_ROOT / ".env"
KST = ZoneInfo("Asia/Seoul")

LOCAL_DB_PREFIX = "jdbc:postgresql://postgres:"     # compose 안에서 로컬 postgres 컨테이너를 부르는 주소
FINISHED = frozenset({"SUCCEEDED", "FAILED", "CANCELED", "SUPERSEDED"})
REJECTED_EXPECTED = "FAILED · SPRING_REJECTED"
POLL_SECONDS = 3
TRACE_WAIT_SECONDS = 60                             # LangSmith 에 실행이 올라와 조회되기까지 기다리는 시간


class Skipped(Exception):
    """이 업무를 돌릴 조건이 없다 (예: 메뉴 개선 후보 없음). 통과로 세지 않는다."""


class CannotStart(Exception):
    """스모크 전체를 시작할 수 없다 (종료 코드 2)."""


# ---------- 결과 한 줄 ----------


@dataclass
class Row:
    key: str
    label: str
    expected: str = "SUCCEEDED"
    required: tuple[str, ...] = ("saved", "trace_match", "trace_root", "no_leaks")
    job_id: int | None = None
    status: str = "-"                   # SUCCEEDED · FAILED · <오류 코드> · TIMEOUT · SKIPPED · ERROR
    seconds: float | None = None
    saved: bool | None = None           # ③ 결과 조회
    trace_match: bool | None = None     # ④ 로컬 DB 추적 ID
    trace_root: bool | None = None      # ⑤ LangSmith 루트 실행
    no_leaks: bool | None = None        # ⑥ 개인정보 점검
    trace_id: str | None = None
    note: str = ""

    @property
    def passed(self) -> bool:
        return self.status == self.expected and all(getattr(self, name) is True for name in self.required)


def mark(value: bool | None) -> str:
    return "-" if value is None else ("✅" if value else "❌")


def render_table(rows: Iterable[Row]) -> str:
    lines = [
        "| 업무 | 작업 | 결과 | 시간(초) | 저장·조회 | 추적 ID 일치 | LangSmith 루트 | 개인정보 점검 | 판정 | 추적 ID | 비고 |",
        "|---|---|---|---|---|---|---|---|---|---|---|",
    ]
    for row in rows:
        seconds = "-" if row.seconds is None else f"{row.seconds:.0f}"
        verdict = "건너뜀" if row.status == "SKIPPED" else ("통과" if row.passed else "실패")
        lines.append(
            f"| {row.label} | {row.job_id or '-'} | {row.status} | {seconds} | {mark(row.saved)} | {mark(row.trace_match)} "
            f"| {mark(row.trace_root)} | {mark(row.no_leaks)} | {verdict} | {row.trace_id or '-'} | {row.note} |"
        )
    return "\n".join(lines)


# ---------- 판정 함수 (tests/test_smoke.py) ----------


def is_local_db_url(url: str | None) -> bool:
    """Spring 컨테이너의 DB_URL 이 로컬 postgres 컨테이너인가. 값이 없으면 compose 기본값(로컬)이 아니라 확인 실패로 본다."""
    return bool(url) and url.startswith(LOCAL_DB_PREFIX)


def env_value(env: list[str], name: str) -> str | None:
    """docker inspect 의 ["KEY=VALUE", …] 에서 값 하나를 꺼낸다."""
    prefix = f"{name}="
    return next((item[len(prefix):] for item in env if item.startswith(prefix)), None)


def sales_periods(today: date) -> dict[str, str]:
    """어제까지 7일 + 그 앞 7일 (두 기간 모두 어제까지만 된다)."""
    to = today - timedelta(days=1)
    start = to - timedelta(days=6)
    return {
        "from": start.isoformat(), "to": to.isoformat(),
        "compareFrom": (start - timedelta(days=7)).isoformat(), "compareTo": (start - timedelta(days=1)).isoformat(),
    }


def pick_recipe_menu(menus: list[dict]) -> dict:
    """삭제되지 않은 기본 메뉴 중 레시피가 없는 것을 먼저, 없으면 첫 기본 메뉴."""
    base = [menu for menu in menus if menu.get("menuType") == "MENU" and menu.get("deletedAt") is None]
    if not base:
        raise Skipped("기본 메뉴 없음")
    return next((menu for menu in base if not menu.get("hasRecipe")), base[0])


def trace_ids_match(job_trace: str | None, suggestion_id: int | None, suggestion_trace: str | None) -> bool:
    """작업에 추적 ID 가 있고, 결과 제안이 있으면 제안의 추적 ID 도 같다."""
    if not job_trace:
        return False
    return suggestion_id is None or suggestion_trace == job_trace


def parse_trace_row(output: str) -> tuple[str | None, int | None, str | None]:
    """psql -At -F "|" 한 줄 → (ai_job 추적 ID, 결과 제안 번호, 제안 추적 ID). 빈 칸은 None, 행이 없으면 모두 None."""
    line = output.strip()
    if not line:
        return None, None, None
    job_trace, suggestion_id, suggestion_trace = (part or None for part in line.split("|"))
    return job_trace, int(suggestion_id) if suggestion_id else None, suggestion_trace


def parse_record_row(output: str) -> tuple[str | None, int | None]:
    """psql -At -F "|" 한 줄 → (ai_job 추적 ID, 고친 횟수). 빈 칸은 None, 행이 없으면 모두 None."""
    line = output.strip()
    if not line:
        return None, None
    trace_id, revisions = (part or None for part in line.split("|"))
    return trace_id, int(revisions) if revisions else None


def trace_result(runs: list[dict], trace_id: str) -> tuple[bool, int]:
    """(루트 실행이 있는가, 개인정보 점검 걸린 수)."""
    root = any(str(run.get("id")) == trace_id and run.get("parent_run_id") is None for run in runs)
    _, found = check_runs(runs)
    return root, len(found)


def wait_until(read: Callable[[], dict], timeout: float, *, interval: float = POLL_SECONDS,
               clock: Callable[[], float] = time.monotonic, sleep: Callable[[float], None] = time.sleep) -> dict | None:
    """read() 의 status 가 끝난 상태가 될 때까지 기다린다. 제한 시간을 넘기면 None."""
    deadline = clock() + timeout
    while True:
        view = read()
        if view.get("status") in FINISHED:
            return view
        if clock() >= deadline:
            return None
        sleep(interval)


# ---------- 바깥 연결 ----------


class Spring:
    """화면과 같은 공개 API (토큰 필요). 로그인 토큰이 만료돼 401 이 오면 한 번 다시 로그인하고 같은 요청을 다시 보낸다
    (토큰은 30분짜리라 긴 품질 평가 · evals/coupon.py 도중에 만료된다. 401 은 처리되지 않은 요청이라 다시 보내도 중복되지 않는다)."""

    def __init__(self, base_url: str, http: httpx.Client | None = None):
        self._http = http or httpx.Client(base_url=base_url, timeout=30)
        self._credentials: tuple[str, str] | None = None
        self.store_id: int | None = None

    def login(self, login_id: str, password: str) -> None:
        self._credentials = (login_id, password)
        self._authenticate()
        stores = self.get("/api/stores")["content"]
        if not stores:
            raise CannotStart("이 계정에 매장이 없습니다")
        self.store_id = stores[0]["storeId"]

    def _authenticate(self) -> None:
        login_id, password = self._credentials
        response = self._http.post("/api/auth/login", json={"loginId": login_id, "password": password},
                                   headers={"X-Nansogong-Auth": "1"})
        if response.status_code != 200:
            raise CannotStart(f"로그인 실패 ({response.status_code})")
        self._http.headers["Authorization"] = f"Bearer {response.json()['accessToken']}"

    def _send(self, method: str, path: str, **kwargs) -> Any:
        response = self._http.request(method, path, **kwargs)
        if response.status_code == 401 and self._credentials:
            self._authenticate()
            response = self._http.request(method, path, **kwargs)
        response.raise_for_status()
        return response.json()

    def _store(self, path: str) -> str:
        return f"/api/stores/{self.store_id}{path}"

    def get(self, path: str, **params) -> Any:
        return self._send("GET", path, params=params or None)

    def store_get(self, path: str, **params) -> Any:
        return self.get(self._store(path), **params)

    def store_post(self, path: str, body: dict | None = None, **params) -> Any:
        return self._send("POST", self._store(path), json=body, params=params or None)

    def job(self, job_id: int) -> dict:
        return self.store_get(f"/agent/jobs/{job_id}")


class LocalDb:
    """compose 의 로컬 postgres 컨테이너 (Spring 표). 컨테이너 안의 psql 로 읽기만 한다 (.env 의 DB 계정 · 팀 DB 를 쓰지 않는다)."""

    QUERY = ("SELECT j.langsmith_trace_id, j.suggestion_id, s.langsmith_trace_id FROM ai_job j "
             "LEFT JOIN suggestion s ON s.suggestion_id = j.suggestion_id WHERE j.ai_job_id = {job_id}")
    # 품질 평가(evals/live.py)용: 작업의 추적 ID 와 결과 제안을 만들 때 고친 횟수 (generation_context 는 화면 API 에 없다)
    RECORD_QUERY = ("SELECT j.langsmith_trace_id, s.generation_context->>'revisions' FROM ai_job j "
                    "LEFT JOIN suggestion s ON s.suggestion_id = j.suggestion_id WHERE j.ai_job_id = {job_id}")

    def _query(self, sql: str) -> str:
        command = f'psql -U "$POSTGRES_USER" -d "$POSTGRES_DB" -At -F "|" -c "{sql}"'
        try:
            return subprocess.run(["docker", "compose", "exec", "-T", "postgres", "sh", "-c", command], cwd=REPO_ROOT,
                                  capture_output=True, text=True, check=True).stdout
        except (OSError, subprocess.CalledProcessError):
            raise RuntimeError("로컬 postgres 컨테이너에서 ai_job 을 읽지 못함") from None

    def trace_ids(self, job_id: int) -> tuple[str | None, int | None, str | None]:
        """(ai_job 추적 ID, 결과 제안 번호, 제안 추적 ID)."""
        return parse_trace_row(self._query(self.QUERY.format(job_id=int(job_id))))

    def job_record(self, job_id: int) -> tuple[str | None, int | None]:
        """(ai_job 추적 ID, 결과 제안의 고친 횟수). 제안이 없거나 칸이 없으면 고친 횟수는 None."""
        return parse_record_row(self._query(self.RECORD_QUERY.format(job_id=int(job_id))))


def check_spring_uses_local_db() -> None:
    """Spring 컨테이너의 DB_URL 이 로컬 postgres 가 아니면 멈춘다. 값은 출력하지 않는다."""
    try:
        container = subprocess.run(["docker", "compose", "ps", "-q", "app"], cwd=REPO_ROOT, capture_output=True,
                                   text=True, check=True).stdout.strip()
        if not container:
            raise CannotStart("Spring 컨테이너(app)가 떠 있지 않습니다")
        inspected = subprocess.run(["docker", "inspect", "--format", "{{json .Config.Env}}", container],
                                   capture_output=True, text=True, check=True).stdout
    except (OSError, subprocess.CalledProcessError):
        raise CannotStart("docker 로 Spring 컨테이너를 확인하지 못했습니다") from None
    if not is_local_db_url(env_value(json.loads(inspected), "DB_URL")):
        raise CannotStart("Spring 컨테이너가 로컬 postgres 가 아닌 DB 를 씁니다. `DB_URL= docker compose up -d` 로 다시 띄우세요")


# ---------- 업무별 시작 · 결과 조회 ----------
# start(spring) → (작업 응답, 결과 조회에 쓸 값), read(spring, 끝난 작업, 값) → 결과를 읽었는가


@dataclass(frozen=True)
class Case:
    key: str
    label: str
    start: Callable[[Spring], tuple[dict, Any]]
    read: Callable[[Spring, dict, Any], bool]


def read_suggestion(spring: Spring, job: dict, _) -> bool:
    return job.get("suggestionId") is not None and spring.store_get(f"/agent/suggestions/{job['suggestionId']}")[
        "suggestionId"] == job["suggestionId"]


def start_recipe(spring: Spring) -> tuple[dict, Any]:
    menu = pick_recipe_menu(spring.store_get("/menus"))
    return spring.store_post(f"/menus/{menu['id']}/recipe-drafts"), None


def start_new_menu(spring: Spring) -> tuple[dict, Any]:
    return spring.store_post("/menus/new-menu-suggestions", {}), None


def read_new_menu(spring: Spring, job: dict, _) -> bool:
    return job.get("suggestionId") is not None and bool(
        spring.store_get(f"/menus/new-menu-suggestions/{job['suggestionId']}"))


def start_menu_improve(spring: Spring) -> tuple[dict, Any]:
    candidates = spring.store_get("/menus/improve-candidates")["candidates"]
    if not candidates:
        raise Skipped("메뉴 개선 후보 없음")
    menu_id = candidates[0]["menuId"]
    return spring.store_post(f"/menus/{menu_id}/improve-suggestions"), menu_id


def read_menu_improve(spring: Spring, job: dict, menu_id: int) -> bool:
    return job.get("suggestionId") is not None and bool(
        spring.store_get(f"/menus/{menu_id}/improve-suggestions/{job['suggestionId']}"))


def start_coupon(spring: Spring) -> tuple[dict, Any]:
    return spring.store_post("/coupons/suggestion-jobs"), None


def start_sales(spring: Spring) -> tuple[dict, Any]:
    periods = sales_periods(datetime.now(KST).date())
    return spring.store_post("/agent/sales-analysis", periods), periods


def read_sales(spring: Spring, job: dict, periods: dict) -> bool:
    found = spring.store_get("/agent/sales-analysis", **periods)
    return found.get("result") is not None and found.get("resultJobId") == job["jobId"]


def start_home(spring: Spring) -> tuple[dict, Any]:
    """다시 분석(refresh=true)으로 새 작업을 시작한다."""
    running = spring.store_post("/agent/home-analysis", refresh="true").get("runningJob")
    if running is None:
        raise RuntimeError("다시 분석이 새 작업을 시작하지 않음")
    return running, None


def read_home(spring: Spring, job: dict, _) -> bool:
    """같은 날 다시 부르면 새로 시작하지 않고 방금 결과를 돌려준다."""
    found = spring.store_post("/agent/home-analysis")
    return found.get("result") is not None and found.get("resultJobId") == job["jobId"]


CASES = (
    Case("recipe", "레시피 초안", start_recipe, read_suggestion),
    Case("new_menu", "신메뉴 추천", start_new_menu, read_new_menu),
    Case("menu_improve", "메뉴 개선 추천", start_menu_improve, read_menu_improve),
    Case("coupon", "쿠폰 제안", start_coupon, read_suggestion),
    Case("sales", "매출 AI 분석", start_sales, read_sales),
    Case("home", "홈 AI 운영 분석 (다시 분석)", start_home, read_home),
)
REJECTED_KEY = "rejected"


# ---------- 실행 ----------


@dataclass
class Smoke:
    spring: Spring
    db: LocalDb
    langsmith: Client
    project: str
    ai_url: str
    ai_token: str
    timeout: float
    rows: list[Row] = field(default_factory=list)

    def run_case(self, case: Case) -> Row:
        row = Row(case.key, case.label)
        started = time.monotonic()
        try:
            job, extra = case.start(self.spring)
            row.job_id = job["jobId"]
            done = wait_until(lambda: self.spring.job(row.job_id), self.timeout)
            row.seconds = time.monotonic() - started
            if done is None:
                row.status = "TIMEOUT"
                return row
            row.status = done["status"] if done["status"] != "FAILED" else (done.get("errorCode") or "FAILED")
            if row.status != "SUCCEEDED":
                return row
            row.saved = case.read(self.spring, done, extra)
            self.check_trace(row)
        except Skipped as reason:
            row.status, row.note = "SKIPPED", str(reason)
        except httpx.HTTPStatusError as error:
            row.status, row.note = "ERROR", f"{error.request.method} {error.request.url.path} → {error.response.status_code}"
        except (httpx.HTTPError, RuntimeError) as error:
            row.status, row.note = "ERROR", type(error).__name__ + (f": {error}" if isinstance(error, RuntimeError) else "")
        return row

    def check_trace(self, row: Row) -> None:
        job_trace, suggestion_id, suggestion_trace = self.db.trace_ids(row.job_id)
        row.trace_id = job_trace
        row.trace_match = trace_ids_match(job_trace, suggestion_id, suggestion_trace)
        if not job_trace:
            return
        deadline = time.monotonic() + TRACE_WAIT_SECONDS
        while True:
            runs = [run.model_dump() for run in self.langsmith.list_runs(project_name=self.project, trace_id=job_trace)]
            root, leaks = trace_result(runs, job_trace)
            if root or time.monotonic() >= deadline:
                break
            time.sleep(POLL_SECONDS)
        row.trace_root, row.no_leaks = root, root and leaks == 0
        if leaks:
            row.note = f"개인정보 점검 {leaks}건: python -m scripts.check_traces 로 위치 확인"

    def run_rejected(self) -> Row:
        """Spring 에 없는 작업 번호로 Python 에 직접 넣는다 → 맥락 조회 404 → SPRING_REJECTED."""
        row = Row(REJECTED_KEY, "실패 경로 (없는 작업 → 맥락 404)", expected=REJECTED_EXPECTED, required=())
        job_id = 2_000_000_000 + random.randrange(100_000_000)   # 로컬 Spring ai_job 번호와 겹치지 않는 큰 번호
        row.job_id = job_id
        headers = {INTERNAL_TOKEN_HEADER: self.ai_token}
        started = time.monotonic()
        try:
            with httpx.Client(base_url=self.ai_url, headers=headers, timeout=30) as ai:
                accepted = ai.post("/jobs", json={"jobId": job_id, "jobType": "COUPON_SUGGEST",
                                                  "workflowKey": f"smoke-rejected-{job_id}", "input": {}})
                accepted.raise_for_status()

                def read() -> dict:
                    response = ai.get(f"/jobs/{job_id}")
                    response.raise_for_status()
                    return response.json()

                done = wait_until(read, self.timeout)
            row.seconds = time.monotonic() - started
            if done is None:
                row.status = "TIMEOUT"
            else:
                row.status = f"{done['status']} · {done.get('errorCode')}" if done.get("errorCode") else done["status"]
        except httpx.HTTPStatusError as error:
            row.status, row.note = "ERROR", f"{error.request.method} {error.request.url.path} → {error.response.status_code}"
        except httpx.HTTPError as error:
            row.status, row.note = "ERROR", type(error).__name__
        return row


def git_commit() -> str:
    try:
        return subprocess.run(["git", "rev-parse", "--short", "HEAD"], cwd=REPO_ROOT, capture_output=True, text=True,
                              check=True).stdout.strip()
    except (OSError, subprocess.CalledProcessError):
        return "-"


def main() -> int:
    keys = [case.key for case in CASES] + [REJECTED_KEY]
    parser = argparse.ArgumentParser(description="업무별 연동 스모크 (실제 Spring · 실제 모델 · 실제 LangSmith)")
    parser.add_argument("--only", action="append", choices=keys, help="돌릴 업무 (여러 번 줄 수 있다. 기본: 전부)")
    parser.add_argument("--spring-url", default="http://localhost:8080")
    parser.add_argument("--ai-url", default="http://localhost:8001")
    parser.add_argument("--timeout", type=float, default=300, help="작업 하나를 기다리는 초 (기본 300)")
    parser.add_argument("--out", type=Path, help="결과 표를 이 md 파일로도 저장")
    parser.add_argument("--env-file", type=Path, default=ENV_FILE, help="읽을 .env (기본: 저장소 루트의 .env)")
    args = parser.parse_args()
    selected = set(args.only or keys)

    settings = Settings(_env_file=args.env_file)
    login_id, password = os.environ.get("SMOKE_LOGIN_ID"), os.environ.get("SMOKE_PASSWORD")
    try:
        if not login_id or not password:
            raise CannotStart("SMOKE_LOGIN_ID · SMOKE_PASSWORD 환경변수가 없습니다")
        if not settings.langsmith_tracing or not settings.langsmith_api_key.get_secret_value():
            raise CannotStart("LANGSMITH_TRACING 이 꺼져 있거나 LANGSMITH_API_KEY 가 없습니다 (.env)")
        if REJECTED_KEY in selected and not settings.ai_service_token.get_secret_value():
            raise CannotStart("AI_SERVICE_TOKEN 이 없습니다 (.env)")
        check_spring_uses_local_db()
        spring = Spring(args.spring_url)
        spring.login(login_id, password)
    except CannotStart as reason:
        print(f"시작하지 못했습니다: {reason}")
        return 2

    smoke = Smoke(
        spring=spring, db=LocalDb(),
        langsmith=Client(api_key=settings.langsmith_api_key.get_secret_value()), project=settings.langsmith_project,
        ai_url=args.ai_url, ai_token=settings.ai_service_token.get_secret_value(), timeout=args.timeout,
    )
    header = (f"스모크 {datetime.now(KST):%Y-%m-%d %H:%M} · 커밋 {git_commit()} · 모델 {settings.model_name()} "
              f"· LangSmith {settings.langsmith_project} · 매장 {spring.store_id}")
    print(header)
    for case in CASES:
        if case.key in selected:
            print(f"- {case.label} …", flush=True)
            smoke.rows.append(smoke.run_case(case))
    if REJECTED_KEY in selected:
        print("- 실패 경로 …", flush=True)
        smoke.rows.append(smoke.run_rejected())

    table = render_table(smoke.rows)
    passed = sum(row.passed for row in smoke.rows)
    summary = f"{len(smoke.rows)}건 중 {passed}건 통과"
    print(f"\n{table}\n\n{summary}")
    if args.out:
        args.out.write_text(f"{header}\n\n{table}\n\n{summary}\n", encoding="utf-8")
    return 0 if passed == len(smoke.rows) else 1


if __name__ == "__main__":
    sys.exit(main())
