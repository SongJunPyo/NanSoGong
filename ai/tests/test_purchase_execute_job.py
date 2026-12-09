"""주문서 만들기 AI 작업(PURCHASE_EXECUTE) 흐름 (#40 · #408).

실제 Postgres 작업 등록부 · 체크포인트 + 가짜 Spring(토큰 API) + 가짜 실행기(tests/fake_browser.py, HTTP 계약 그대로)
+ 정해 둔 순서로 고르는 가짜 선택기. 실제 실행기 · 쇼핑몰 · 모델은 부르지 않는다.
"""

import json
from datetime import UTC, datetime, timedelta
from pathlib import Path

from app.clients.spring import SpringRejected
from app.jobs.handlers import PurchaseExecuteHandler
from app.jobs.worker import Worker
from app.models.browser import BrowserAction, BrowserErrorCode, BrowserRequest
from app.models.job import JobAccept, JobErrorCode, JobStatus, JobType
from app.models.purchase_execute import CommandToken
from tests.conftest import expire_lease
from tests.fake_browser import COMMAND_ID, FakeBrowser, executor_transport
from tests.fakes import FakeSpring
from tests.test_tracing import recording  # noqa: F401 (pytest 픽스처: 기록용 LangSmith 클라이언트)

EXECUTOR = "http://executor:10000"
TOKEN = "cmd-token-s3cret"
JOB_ID = 31


CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"


def contract(folder: str, name: str) -> dict:
    return json.loads((CONTRACTS / folder / name).read_text(encoding="utf-8"))


def job_input() -> dict:
    """계약 예시 작업 입력(명령 번호만)을 가짜 실행기의 명령 번호로."""
    return contract("purchase-execute", "job.params.json") | {"commandId": COMMAND_ID}


def checkout_command() -> dict:
    """토큰 응답 예시의 명령을 가짜 쇼핑몰 상품(원두 홀빈 1 · 우유 3)으로 바꾼다."""
    command = contract("purchase-execute", "token.response.json")["command"] | {"commandId": COMMAND_ID}
    command["payload"]["items"] = [
        {"approvalId": 301, "productId": "5100201", "optionId": "OPT-WHOLE", "optionName": "홀빈", "qty": 1,
         "sellerName": "새벽곳간", "deliverBy": "2026-12-09"},
        {"approvalId": 305, "productId": "5100101", "optionId": "OPT-DEFAULT", "optionName": "기본", "qty": 3,
         "sellerName": "새벽곳간", "deliverBy": "2026-12-09"},
    ]
    return command


def act(action, **fields) -> BrowserRequest:
    return BrowserRequest(action=action, **fields)


# 원두 홀빈 담기 → 우유 상품 열기 · 수량 3 · 담기 → 장바구니 → [주문하기] (tests/test_browser_tasks.py 와 같은 순서)
CHECKOUT_STEPS = [
    act(BrowserAction.CLICK, ref="o1"), act(BrowserAction.CLICK, ref="c1"),
    act(BrowserAction.OPEN, path="/goods/5100101"), act(BrowserAction.CLICK, ref="q2"), act(BrowserAction.CLICK, ref="q2"),
    act(BrowserAction.CLICK, ref="c1"), act(BrowserAction.OPEN, path="/cart"), act(BrowserAction.CLICK, ref="e40"),
]


class Scripted:
    def __init__(self, steps, on_pick=None):
        self._steps = list(steps)
        self._on_pick = on_pick
        self.goals: list[str] = []

    def pick(self, goal, page, notes, done):
        self.goals.append(goal)
        if self._on_pick:
            self._on_pick()
        return self._steps.pop(0)


class ExecuteSpring(FakeSpring):
    """토큰 API 만 있는 가짜 Spring. token 에 예외를 넣으면 그 예외로 답한다. 응답에는 명령 본문(command)이 같이 온다."""

    def __init__(self, token: str | Exception = TOKEN, command: dict | None = None):
        super().__init__([])
        self.token = token
        self.command = command or checkout_command()
        self.token_requests: list[tuple[int, str]] = []

    def get_command_token(self, job_id, command_id):
        self.token_requests.append((job_id, str(command_id)))
        if isinstance(self.token, Exception):
            raise self.token
        return CommandToken.model_validate({
            "commandId": str(command_id), "commandToken": self.token,
            "expiresAt": (datetime.now(UTC) + timedelta(minutes=20)).isoformat(), "command": self.command,
        })


def run_job(registry, checkpointer, browser, picker, spring=None, executor_url=EXECUTOR, tracing=None):
    spring = spring or ExecuteSpring()
    registry.accept(JobAccept(job_id=JOB_ID, job_type=JobType.PURCHASE_EXECUTE, workflow_key=f"CHECKOUT:{COMMAND_ID}",
                              input=job_input()))
    handler = PurchaseExecuteHandler(spring, picker, executor_url, transport=executor_transport(browser, TOKEN))
    worker = Worker(registry, {JobType.PURCHASE_EXECUTE: handler}, spring, checkpointer, "worker-a", tracing)
    worker.run_once()
    return registry.get(JOB_ID), spring


def test_job_drives_browser_to_checkout_and_succeeds(registry, checkpointer):
    browser = FakeBrowser()
    picker = Scripted(CHECKOUT_STEPS)

    job, spring = run_job(registry, checkpointer, browser, picker)

    assert job.status == JobStatus.SUCCEEDED and job.error_code is None
    assert spring.token_requests == [(JOB_ID, COMMAND_ID)]
    assert browser.checkout == [("5100201", "홀빈", 1), ("5100101", None, 3)]
    assert "홀빈" in picker.goals[0] and "수량 3개" in picker.goals[0]      # 목표는 작업 입력의 명령으로 만든다


def test_token_stays_out_of_job_input_checkpoint_and_reports(registry, checkpointer, pool):
    job, spring = run_job(registry, checkpointer, FakeBrowser(), Scripted(CHECKOUT_STEPS))

    assert job.status == JobStatus.SUCCEEDED
    with pool.connection() as conn:
        rows = conn.execute(
            "SELECT input::text AS t FROM job UNION ALL SELECT checkpoint::text FROM checkpoints "
            "UNION ALL SELECT encode(blob, 'escape') FROM checkpoint_blobs WHERE blob IS NOT NULL "
            "UNION ALL SELECT encode(blob, 'escape') FROM checkpoint_writes"
        ).fetchall()
    stored = [row["t"] for row in rows]
    assert any(COMMAND_ID in text for text in stored)              # 작업 입력 · 상태가 실제로 저장됐다
    assert not any(TOKEN in text for text in stored)
    assert TOKEN not in repr(spring.reports)


def test_nothing_secret_reaches_langsmith(registry, checkpointer, recording):  # noqa: F811
    tracing, client = recording

    run_job(registry, checkpointer, FakeBrowser(), Scripted(CHECKOUT_STEPS), tracing=tracing)
    tracing.flush()

    sent = json.dumps(client.sent, ensure_ascii=False)
    assert "CHECKOUT_REACHED" in sent                               # 노드 입출력이 실제로 추적됐다
    assert "1. open /goods/5100201 → OK" in sent                    # AI 가 한 행동이 순서대로 보인다
    assert TOKEN not in sent


def test_job_extends_its_lease_while_the_browser_runs(registry, checkpointer):
    seen = []
    picker = Scripted(CHECKOUT_STEPS, on_pick=lambda: seen.append(registry.get(JOB_ID).lease_expires_at))

    run_job(registry, checkpointer, FakeBrowser(), picker)

    # 기본 5분이 아니라 처리기 기한(15분)으로 늘린 뒤 조작한다 (노드 하나가 5분을 넘길 수 있다)
    assert seen[0] - datetime.now(UTC) > timedelta(minutes=10)


def test_step_limit_fails_job(registry, checkpointer):
    job, _ = run_job(registry, checkpointer, FakeBrowser(max_steps=3), Scripted(CHECKOUT_STEPS))

    assert (job.status, job.error_code) == (JobStatus.FAILED, JobErrorCode.STEP_LIMIT)


def test_command_ended_by_executor_fails_job_without_retry(registry, checkpointer):
    browser = FakeBrowser(fail=[BrowserErrorCode.COMMAND_FINISHED])

    job, _ = run_job(registry, checkpointer, browser, Scripted(CHECKOUT_STEPS))

    assert (job.status, job.error_code, job.attempts) == (JobStatus.FAILED, JobErrorCode.COMMAND_ENDED, 1)


def test_token_rejected_by_executor_fails_job_without_retry(registry, checkpointer):
    # Spring 이 준 토큰을 실행기가 받지 않는다 (401). 다시 해도 같아서 다시 시도하지 않는다
    job, _ = run_job(registry, checkpointer, FakeBrowser(), Scripted(CHECKOUT_STEPS), spring=ExecuteSpring("other-token"))

    assert (job.status, job.error_code, job.attempts) == (JobStatus.FAILED, JobErrorCode.COMMAND_ENDED, 1)


class Failing(Scripted):
    """몇 번 고른 뒤 모델 호출이 실패한다 (예: Claude 5xx · 시간 초과)."""

    def __init__(self, steps, after: int):
        super().__init__(steps)
        self._left = after

    def pick(self, goal, page, notes, done):
        if self._left == 0:
            raise TimeoutError("모델 응답 없음")
        self._left -= 1
        return super().pick(goal, page, notes, done)


def test_error_after_browsing_started_is_not_retried(registry, checkpointer):
    # 원두를 담은 뒤 모델 호출이 실패한다. 다시 시도하면 원두를 또 담으므로 다시 하지 않고 끝낸다
    browser = FakeBrowser()

    job, _ = run_job(registry, checkpointer, browser, Failing(CHECKOUT_STEPS, after=2))

    assert (job.status, job.error_code, job.attempts) == (JobStatus.FAILED, JobErrorCode.BROWSER_ERROR, 1)
    assert len(browser.cart) == 1 and browser.checkout is None


def test_temporary_token_error_is_retried(registry, checkpointer, pool):
    # 토큰 받기의 일시 오류는 장바구니를 건드리기 전이라 다시 시도한다
    spring = ExecuteSpring(ConnectionError("Spring 잠시 응답 없음"))

    job, _ = run_job(registry, checkpointer, FakeBrowser(), Scripted(CHECKOUT_STEPS), spring=spring)
    assert (job.status, job.attempts) == (JobStatus.RUNNING, 1)          # 실패로 끝내지 않고 나중에 다시

    spring.token = TOKEN
    expire_lease(pool, JOB_ID)
    Worker(registry, {JobType.PURCHASE_EXECUTE: PurchaseExecuteHandler(
        spring, Scripted(CHECKOUT_STEPS), EXECUTOR, transport=executor_transport(FakeBrowser(), TOKEN))},
        spring, checkpointer, "worker-b").run_once()

    assert registry.get(JOB_ID).status == JobStatus.SUCCEEDED


def test_token_api_refusal_fails_job_without_browsing(registry, checkpointer):
    browser = FakeBrowser()
    spring = ExecuteSpring(SpringRejected("GET /internal/ai-jobs/31/commands/…/token → 409"))

    job, _ = run_job(registry, checkpointer, browser, Scripted(CHECKOUT_STEPS), spring=spring)

    assert (job.status, job.error_code) == (JobStatus.FAILED, JobErrorCode.SPRING_REJECTED)
    assert browser.cart == [] and browser.checkout is None


def test_token_response_with_non_checkout_command_fails_job_without_browsing(registry, checkpointer):
    # 같은 토큰 API 가 조회 명령도 돌려줄 수 있다. 주문서 명령이 아니면 조작하지 않는다
    browser = FakeBrowser()
    lookup = contract("executor", "command.lookup-product.json") | {"commandId": COMMAND_ID}

    job, _ = run_job(registry, checkpointer, browser, Scripted(CHECKOUT_STEPS), spring=ExecuteSpring(command=lookup))

    assert (job.status, job.error_code, job.attempts) == (JobStatus.FAILED, JobErrorCode.SPRING_REJECTED, 1)
    assert browser.cart == [] and browser.checkout is None


def test_missing_executor_url_fails_job_without_asking_for_token(registry, checkpointer):
    job, spring = run_job(registry, checkpointer, FakeBrowser(), Scripted([]), executor_url="")

    assert (job.status, job.error_code) == (JobStatus.FAILED, JobErrorCode.EXECUTOR_NOT_CONFIGURED)
    assert spring.token_requests == []
