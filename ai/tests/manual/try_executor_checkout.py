"""수동 확인: 실제 데모 쇼핑몰 + 실행기(이 프로세스 안) + 실제 모델로 주문서 명령 하나를 돌리고 행동 기록을 본다 (#461 · #462).

    cd demo-mall && npm run dev                                  # 먼저 새벽곳간을 띄운다 (http://localhost:3100)
    cd ai
    python -m tests.manual.try_executor_checkout                 # 우유(기본) 2개 + 원두(홀빈) 1개
    python -m tests.manual.try_executor_checkout --item 5100102:51001021:기본:3:새벽곳간 --item 5100201:51002011:홀빈:1:한빛로스터스
    python -m tests.manual.try_executor_checkout --show-pages    # 모델이 받은 화면 글(가린 것)도 출력

- Spring · Docker 를 쓰지 않는다. 쇼핑몰 연결 토큰은 쇼핑몰 연결 API 로 직접 받는다 (시드 회원 cafe01, 개발 서버 기본 비밀값.
  쇼핑몰에 NANSOGONG_CLIENT_SECRET 을 바꿔 띄웠으면 같은 값을 MALL_CONNECT_CLIENT_SECRET 으로 넣는다)
- 실행기: 쇼핑몰 로그인 · 브라우저 도구 API 를 이 프로세스 안에서 띄운다 (executor/session · running · api).
  명령 받기 · 결과 보고(Spring)는 하지 않는다. 내 PC 의 Chromium 이 쇼핑몰을 연다 (playwright install chromium 필요)
- 워커: 실제 조작 루프 · 선택기 (app/browser_tasks.py). 실제 모델을 부른다 (과금). 행동 하나에 모델 호출 한 번이다.
  키 · 모델은 .env 의 AI_PROVIDER · AI_MODEL · ANTHROPIC_API_KEY(또는 OPENAI_*)를 읽는다. 키 값은 출력하지 않는다
- 출력: 고른 행동 · 이유, 끝난 이유 · 요청 수 · 모델 호출 수, 행동 기록(가린 값), 실행기가 끝낸 이유 · 마지막 화면 경로
- 쇼핑몰에 장바구니 · 주문서가 만들어진다 (결제하지 않는다). 쇼핑몰 저장소는 브라우저 임시 폴더라 끝나면 지워진다
- pytest 는 test_ 로 시작하는 파일만 모으므로 자동 테스트에서 돌지 않는다
"""

import argparse
import asyncio
import os
import socket
import sys
import tempfile
from datetime import UTC, datetime, timedelta
from pathlib import Path
from urllib.parse import urlsplit
from uuid import uuid4

import httpx
import uvicorn

from app.browser_loop import describe
from app.browser_picker import LlmStepPicker
from app.browser_tasks import checkout_task, run_browser_command
from app.config import Settings
from app.models.executor import COMMAND_ADAPTER, CreateCheckoutCommand
from app.worker import FORMAT_ERRORS, PROMPT_CACHE, api_key, build_chat_model
from executor.api import RunningCommands, create_app
from executor.running import RunningCommand
from executor.session import LoginResult, MallSession
from tests.manual.try_browser_loop import ShowingPicker, load_env

MALL = "http://localhost:3100"
# 쇼핑몰 NANSOGONG_REDIRECT_URIS 기본값 중 하나 (돌려보내지는 않는다. code 를 바로 토큰으로 바꾼다)
REDIRECT_URI = "http://localhost:5173/settings/integrations/malls/saebyeok/callback"
RETURN_URL = "http://localhost:5173/"
COMMAND_TOKEN = "manual-check-command-token"           # 이 프로세스 안의 실행기용 (실제 토큰 아님)
# 판매자는 쇼핑몰의 실제 판매자와 같아야 한다 (목표에 "판매자가 다르면 담지 않는다"가 있다)
DEFAULT_ITEMS = ["5100102:51001021:기본:2:새벽곳간", "5100201:51002011:홀빈:1:한빛로스터스"]


def connect_token(mall: str) -> str:
    """쇼핑몰 연결 토큰 (Spring 이 하는 code → 토큰 교환을 여기서 한다). 값은 출력하지 않는다."""
    secret = os.environ.get("MALL_CONNECT_CLIENT_SECRET", "local-mall-connect-secret")
    with httpx.Client(base_url=mall, timeout=20) as http:
        code = http.post("/api/connect/code", json={"clientId": "nansogong", "redirectUri": REDIRECT_URI,
                                                    "returnUrl": RETURN_URL, "loginId": "cafe01"})
        code.raise_for_status()
        token = http.post("/api/connect/token", json={"grantType": "authorization_code", "code": code.json()["code"],
                                                      "redirectUri": REDIRECT_URI, "clientId": "nansogong",
                                                      "clientSecret": secret})
        token.raise_for_status()
        return token.json()["accessToken"]


def checkout_command(items: list[str]) -> CreateCheckoutCommand:
    """--item 상품번호:옵션번호:옵션이름:수량:판매자 → CREATE_CHECKOUT 명령 (실제 명령과 같은 모양)."""
    now = datetime.now(UTC)
    lines = []
    for n, item in enumerate(items, start=1):
        product_id, option_id, option_name, qty, seller = item.split(":", 4)
        lines.append({"approvalId": n, "productId": product_id, "optionId": option_id, "optionName": option_name,
                      "qty": int(qty), "sellerName": seller, "deliverBy": (now + timedelta(days=7)).date().isoformat()})
    return COMMAND_ADAPTER.validate_python({
        "commandId": str(uuid4()), "storeId": 1, "type": "CREATE_CHECKOUT",
        "issuedAt": now.isoformat(), "expiresAt": (now + timedelta(minutes=10)).isoformat(),
        "payload": {"executionId": 1, "items": lines, "maxTotalAmount": 10_000_000},
    })


def free_port() -> int:
    with socket.socket() as s:
        s.bind(("127.0.0.1", 0))
        return s.getsockname()[1]


async def run(command: CreateCheckoutCommand, picker: ShowingPicker) -> None:
    session = MallSession(MALL, Path(tempfile.mkdtemp(prefix="try-executor-")))
    running = RunningCommand(command, COMMAND_TOKEN, session, logged_in=False)
    commands = RunningCommands()
    commands.add(running)
    port = free_port()
    server = uvicorn.Server(uvicorn.Config(create_app(commands), host="127.0.0.1", port=port, log_level="warning"))
    serving = asyncio.create_task(server.serve())
    try:
        await session.start()
        if await session.login(connect_token(MALL)) != LoginResult.OK:
            sys.exit("쇼핑몰 로그인에 실패했습니다 (쇼핑몰이 떠 있는지, 연결 비밀값이 같은지 확인)")
        running.mark_logged_in()
        while not server.started:
            await asyncio.sleep(0.05)
        task = checkout_task(command.payload)
        print(f"목표: {task.goal}\n시작 화면: {task.start_path}\n상한: 요청 {task.limits.max_steps}번 · "
              f"{task.limits.max_seconds:.0f}초\n")
        result = await asyncio.to_thread(run_browser_command, task, picker, f"http://127.0.0.1:{port}",
                                         str(command.command_id), COMMAND_TOKEN)
        print(f"\n결과: {result.outcome.value} · 실행기 요청 {result.steps}번 · 모델 호출 {picker.calls}번")
        print("행동 기록 (가린 값):")
        for n, step in enumerate(result.history, start=1):
            print(f"  {n:>2}. {describe(step)}")
        print(f"실행기가 끝낸 이유: {running.ending.value if running.ending else '-'} · "
              f"마지막 화면: {urlsplit(session.page.url).path}")
    finally:
        server.should_exit = True
        await serving
        await session.close()


def main() -> None:
    parser = argparse.ArgumentParser(description="실제 데모 쇼핑몰 · 실제 모델로 주문서 명령 하나를 돌려 본다")
    parser.add_argument("--item", action="append", help="상품번호:옵션번호:옵션이름:수량:판매자 (여러 번)")
    parser.add_argument("--env-file", type=Path, default=Path(__file__).resolve().parents[3] / ".env")
    parser.add_argument("--show-pages", action="store_true", help="모델이 받은 화면 글(가린 것)도 출력")
    args = parser.parse_args()

    load_env(args.env_file)
    settings = Settings()
    if not api_key(settings):
        sys.exit(f"{settings.ai_provider.value} 키가 .env 에 없습니다")
    print(f"모델: {settings.ai_provider.value} / {settings.model_name()}")
    picker = ShowingPicker(LlmStepPicker(build_chat_model(settings), FORMAT_ERRORS[settings.ai_provider], PROMPT_CACHE[settings.ai_provider]), args.show_pages)
    asyncio.run(run(checkout_command(args.item or DEFAULT_ITEMS), picker))


if __name__ == "__main__":
    main()
