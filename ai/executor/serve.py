"""실행기 실행 명령 (실행기 이미지 기본 명령, #462).

    python -m executor.serve

환경변수
- SPRING_BASE_URL (필수): 실행기가 부를 Spring 주소. 연결 토큰 받기 · 명령 확인 · 결과 보고 (/executor/**)
- SAEBYEOK_MALL_BASE_URL · HANBAGUNI_MALL_BASE_URL (하나 이상 필수): 실행기 Chromium 이 여는 쇼핑몰 주소. 실행기가 도는 곳에서
  닿아야 한다 (배포된 쇼핑몰이면 Spring 과 같은 값, 내 PC compose 는 host.docker.internal). Spring(app.purchase.partner-malls)과
  같은 이름이다. 명령의 쇼핑몰은 연결 토큰 응답의 mallKey 로 고른다 (saebyeok · hanbaguni)
- EXECUTOR_PORT: 기본 10000 (실행기 EC2 보안 그룹, #467)
- EXECUTOR_WORK_DIR: 브라우저 임시 폴더. 기본은 시스템 임시 폴더
필수 값이 없으면 이름만 알려 주고 끝낸다 (값은 출력하지 않는다). 공용 비밀값(INTERNAL_API_TOKEN 등)은 받지 않는다.

시작할 때 전에 비정상 종료로 남은 브라우저 저장 폴더를 지운다. 로그는 표준 출력 JSON 한 줄씩 (app/logs.py).

결과는 명령 종류별로 화면에서 읽는다 (executor/reading.py, read_result).
"""

import asyncio
import logging
import os
import sys
import tempfile
from collections.abc import Mapping
from contextlib import asynccontextmanager
from dataclasses import dataclass
from datetime import UTC, datetime
from pathlib import Path

import httpx
import uvicorn
from fastapi import FastAPI

from app.logs import configure_logging
from app.models.executor import (
    CreateCheckoutCommand,
    ExecutorCommand,
    ExecutorResult,
    ListOrdersCommand,
    LookupProductCommand,
    ResultErrorCode,
    SearchProductsCommand,
)
from executor.api import create_app
from executor.commands import failed_result
from executor.receiver import CommandReceiver
from executor.reading import read_checkout, read_orders, read_product, read_search
from executor.running import Ending
from executor.session import MallSession, clean_stale_profiles

logger = logging.getLogger(__name__)

HOST = "0.0.0.0"
DEFAULT_PORT = 10000
MALL_ENV = {"saebyeok": "SAEBYEOK_MALL_BASE_URL", "hanbaguni": "HANBAGUNI_MALL_BASE_URL"}  # mallKey → 환경변수
SPRING_TIMEOUT = httpx.Timeout(10.0)
SHUTDOWN_WAIT_SECONDS = 30.0                    # 종료 때 처리 · 보고를 기다리는 시간. 컨테이너 종료 대기(compose stop_grace_period 40초) 안에 끝낸다


@dataclass(frozen=True)
class ExecutorSettings:
    spring_base_url: str
    mall_urls: dict[str, str]                   # mallKey → 쇼핑몰 주소 (값이 있는 것만)
    port: int
    work_dir: Path


def missing_settings(env: Mapping[str, str]) -> list[str]:
    """없거나 틀린 환경변수 이름. 처음 명령이 와서야 드러나지 않게 시작할 때 본다."""
    missing = [] if env.get("SPRING_BASE_URL", "").startswith(("http://", "https://")) else ["SPRING_BASE_URL (http(s)://…)"]
    if not any(env.get(name) for name in MALL_ENV.values()):
        missing.append(" · ".join(MALL_ENV.values()) + " 중 하나")
    port = env.get("EXECUTOR_PORT", str(DEFAULT_PORT))
    if not (port.isdigit() and 1 <= int(port) <= 65535):
        missing.append("EXECUTOR_PORT (1 ~ 65535)")
    return missing


def load_settings(env: Mapping[str, str]) -> ExecutorSettings:
    """missing_settings 가 비었을 때만 부른다."""
    return ExecutorSettings(
        spring_base_url=env["SPRING_BASE_URL"],
        mall_urls={key: env[name] for key, name in MALL_ENV.items() if env.get(name)},
        port=int(env.get("EXECUTOR_PORT", DEFAULT_PORT)),
        work_dir=Path(env.get("EXECUTOR_WORK_DIR") or tempfile.gettempdir()),
    )


async def read_result(command: ExecutorCommand, session: MallSession, ending: Ending | None) -> ExecutorResult:
    """명령 종류별 화면 읽기 (executor/receiver.py 의 ResultReader).

    조회 · 검색은 답 화면(finish)에서, 주문서는 [주문하기]로 주문서 화면에 도착해 끝났을 때만 읽는다.
    주문 내역은 AI 워커 없이 로그인한 뒤 바로 읽는다 (ending 이 None).
    """
    if isinstance(command, LookupProductCommand) and ending == Ending.ANSWER:
        return await read_product(command, session)
    if isinstance(command, SearchProductsCommand) and ending == Ending.ANSWER:
        return await read_search(command, session)
    if isinstance(command, CreateCheckoutCommand) and ending == Ending.CHECKOUT_CREATED:
        return await read_checkout(command, session)
    if isinstance(command, ListOrdersCommand):
        return await read_orders(command, session)
    return await read_result_unexpected(command, session, ending)


async def read_result_unexpected(command: ExecutorCommand, session: MallSession, ending: Ending | None) -> ExecutorResult:
    """명령이 예상한 화면에서 끝나지 않았다 (실제로는 거의 없다). 읽을 화면이 없으므로 FAILED · LOOKUP_ERROR 로 보고한다."""
    # 주문서를 만들었는데 실패로 보고하는 경우는 실제 주문서가 남으므로 오류로 남긴다
    log = logger.error if ending == Ending.CHECKOUT_CREATED else logger.warning
    log("예상한 화면에서 끝나지 않아 결과를 LOOKUP_ERROR 로 보고합니다: %s %s %s",
        command.command_id, command.type.value, ending.value if ending else None)
    return failed_result(command, ResultErrorCode.LOOKUP_ERROR, datetime.now(UTC))


def build_app(settings: ExecutorSettings) -> FastAPI:
    spring = httpx.AsyncClient(base_url=settings.spring_base_url, timeout=SPRING_TIMEOUT)
    receiver = CommandReceiver(spring, settings.mall_urls, settings.work_dir, read_result)

    @asynccontextmanager
    async def lifespan(app: FastAPI):
        yield
        # 종료(배포 등): 처리 중인 명령 · 결과 보고를 잠깐 기다린다. 못 끝낸 명령은 Spring 이 만료 전에 다시 보낸다
        try:
            await asyncio.wait_for(receiver.drain(), SHUTDOWN_WAIT_SECONDS)
        except TimeoutError:
            logger.warning("종료: %s초 안에 끝내지 못한 명령은 결과를 보내지 못했습니다", SHUTDOWN_WAIT_SECONDS)
        await spring.aclose()

    return create_app(receiver.running, receiver, lifespan=lifespan)


def main() -> None:
    configure_logging()
    missing = missing_settings(os.environ)
    if missing:
        logger.error("실행기를 띄울 수 없습니다. 필요한 환경변수: %s", ", ".join(missing))
        sys.exit(1)
    settings = load_settings(os.environ)
    settings.work_dir.mkdir(parents=True, exist_ok=True)
    removed = clean_stale_profiles(settings.work_dir)
    logger.info("실행기 시작: 포트 %s, 쇼핑몰 %s, 남은 브라우저 폴더 %s개 지움",
                settings.port, sorted(settings.mall_urls), removed)
    uvicorn.run(build_app(settings), host=HOST, port=settings.port, log_config=None)


if __name__ == "__main__":
    main()
