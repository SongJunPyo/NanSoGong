"""수동 확인: 실제 모델이 메모리 속 데모 쇼핑몰(tests/fake_browser.py)을 조작하는 과정을 한 단계씩 본다 (#461).

    cd ai
    python -m tests.manual.try_browser_loop                     # 주문서 만들기 (원두 홀빈 1개 + 서울우유 3개)
    python -m tests.manual.try_browser_loop --scenario lookup   # 상품 조회 명령 (5100201)
    python -m tests.manual.try_browser_loop --scenario search   # 검색 명령 ('원두')
    python -m tests.manual.try_browser_loop --goal "서울우유 1L 2개를 장바구니에 담고 주문서를 만든다"
    python -m tests.manual.try_browser_loop --show-pages        # 모델이 받은 화면 글(가린 것)도 출력

- 실제 모델을 부른다 (과금). 행동 하나에 모델 호출 한 번이다. 키 · 모델은 .env 의 AI_PROVIDER · AI_MODEL ·
  ANTHROPIC_API_KEY(또는 OPENAI_*)를 읽는다. 키 값은 출력하지 않는다
- 시나리오의 목표 · 시작 화면 · 상한은 실제 명령과 같은 함수(app/browser_tasks.py)로 만든다
- 실행기(#462) 대신 가짜 브라우저를 HTTP 뒤에 두고 실제 클라이언트로 부른다. 쇼핑몰 · Spring 은 부르지 않는다. LangSmith 추적도 끈다
- 화면 글은 가린 것만 출력한다 (모델이 받은 것과 같다). 가짜 쇼핑몰의 계정 이름 · 주소는 가짜 값이다
- pytest 는 test_ 로 시작하는 파일만 모으므로 자동 테스트에서 돌지 않는다
"""

import argparse
import os
import sys
from pathlib import Path

from dataclasses import replace

from app.browser_loop import describe
from app.browser_picker import LlmStepPicker
from app.browser_tasks import checkout_task, lookup_task, run_browser_command, search_task
from app.config import Settings
from app.models.browser import BrowserRequest
from app.models.executor import CreateCheckoutPayload, LookupProductPayload, SearchProductsPayload
from app.worker import FORMAT_ERRORS, api_key, build_chat_model
from tests.fake_browser import COMMAND_ID, PRODUCTS, FakeBrowser, executor_transport

# .env 에서 읽는 칸 (그 밖의 값 · 추적 설정은 읽지 않는다)
ENV_KEYS = ("AI_PROVIDER", "AI_MODEL", "ANTHROPIC_API_KEY", "OPENAI_API_KEY", "OPENAI_MODEL")
TOKEN = "manual-check-token"                            # 가짜 실행기용 (실제 토큰 아님)
CHECKOUT = CreateCheckoutPayload.model_validate({
    "executionId": 1,
    "items": [
        {"approvalId": 1, "productId": "5100201", "optionId": "OPT-WHOLE", "optionName": "홀빈", "qty": 1,
         "sellerName": "새벽곳간", "deliverBy": "2026-12-31"},
        {"approvalId": 2, "productId": "5100101", "optionId": "OPT-DEFAULT", "optionName": "기본", "qty": 3,
         "sellerName": "새벽곳간", "deliverBy": "2026-12-31"},
    ],
    "maxTotalAmount": 40000,
})
SCENARIOS = {
    "checkout": {"task": checkout_task(CHECKOUT), "answer_page": None},
    "lookup": {
        "task": lookup_task(LookupProductPayload(product_id="5100201")),
        "answer_page": lambda path: path == "/goods/5100201",
    },
    "search": {
        "task": search_task(SearchProductsPayload(keyword="원두")),
        "answer_page": lambda path: path.startswith("/search") and "sword=" in path,
    },
}


def load_env(path: Path) -> None:
    """.env 의 모델 칸만 환경변수로 넣는다 (이미 있는 값은 그대로 둔다)."""
    if not path.exists():
        sys.exit(f".env 를 찾지 못했습니다: {path}")
    for line in path.read_text(encoding="utf-8").splitlines():
        key, sep, value = line.partition("=")
        if sep and key.strip() in ENV_KEYS:
            os.environ.setdefault(key.strip(), value.strip().strip('"').strip("'"))
    for name in ("LANGSMITH_TRACING", "LANGCHAIN_TRACING_V2"):
        os.environ[name] = "false"


class ShowingPicker:
    """실제 선택기를 감싸 고를 때마다 행동 · 이유를 출력한다."""

    def __init__(self, picker: LlmStepPicker, show_pages: bool):
        self._picker = picker
        self._show_pages = show_pages
        self.calls = 0

    def pick(self, goal: str, page: str, notes: list[str], done: list[str]) -> BrowserRequest:
        self.calls += 1
        if self._show_pages:
            print(f"\n----- 모델이 받은 화면 ({self.calls}번째 호출) -----\n{page}")
        if notes:
            print(f"      알림: {' / '.join(notes)}")
        try:
            request = self._picker.pick(goal, page, notes, done)
        except Exception as exc:
            print(f"  [{self.calls:>2}] 선택 실패: {type(exc).__name__}")
            raise
        target = request.path or request.ref or ""
        typed = f' "{request.text}"' if request.text else ""
        print(f"  [{self.calls:>2}] {request.action.value} {target}{typed}")
        print(f"       이유: {self._picker.last_reason or '-'}")
        return request


def main() -> None:
    parser = argparse.ArgumentParser(description="실제 모델로 브라우저 조작 루프를 돌려 본다 (가짜 쇼핑몰)")
    parser.add_argument("--scenario", choices=sorted(SCENARIOS), default="checkout")
    parser.add_argument("--goal", help="목표 문장을 바꾼다 (시나리오의 끝내는 조건은 그대로)")
    parser.add_argument("--env-file", type=Path, default=Path(__file__).resolve().parents[3] / ".env")
    parser.add_argument("--show-pages", action="store_true", help="모델이 받은 화면 글(가린 것)도 출력")
    args = parser.parse_args()

    load_env(args.env_file)
    settings = Settings()
    if not api_key(settings):
        sys.exit(f"{settings.ai_provider.value} 키가 .env 에 없습니다")
    scenario = SCENARIOS[args.scenario]
    task = replace(scenario["task"], goal=args.goal) if args.goal else scenario["task"]
    print(f"모델: {settings.ai_provider.value} / {settings.model_name()}")
    print(f"목표: {task.goal}")
    print(f"시작 화면: {task.start_path}")
    print(f"상한: 요청 {task.limits.max_steps}번 · {task.limits.max_seconds:.0f}초\n")

    browser = FakeBrowser(answer_page=scenario["answer_page"])
    picker = ShowingPicker(LlmStepPicker(build_chat_model(settings), FORMAT_ERRORS[settings.ai_provider]), args.show_pages)
    result = run_browser_command(task, picker, "http://executor.invalid", COMMAND_ID, TOKEN,
                                 transport=executor_transport(browser, TOKEN))

    print(f"\n결과: {result.outcome.value} · 실행기 요청 {result.steps}번 · 모델 호출 {picker.calls}번")
    print("행동 기록 (가린 값):")
    for i, step in enumerate(result.history, start=1):
        print(f"  {i:>2}. {describe(step)}")
    cart = [f"{PRODUCTS[pid].name}{' · ' + option if option else ''} × {qty}" for pid, option, qty in browser.cart]
    print(f"장바구니: {', '.join(cart) or '비어 있음'}")
    if browser.checkout is not None:
        print("주문서: 만들어짐 (실제 실행기라면 여기서 승인 범위와 대조한다)")
    elif scenario["answer_page"] is not None:
        print(f"마지막 화면: {browser.path} (finish {'받아들여짐' if browser.finished else '안 됨'})")


if __name__ == "__main__":
    main()
