"""명령 시작 로그인 (#462 · #465). 연결 토큰을 Spring 에서 받아, 그 쇼핑몰을 브라우저로 열고 로그인한다.

- 어느 쇼핑몰을 열지는 연결 토큰 응답의 mallKey 로 고른다 (명령에는 쇼핑몰 칸이 없다). mall_urls = mallKey → 쇼핑몰 주소
- 실패는 LoginFailed (상태 · 오류 코드는 executor/spring.py). 모르는 쇼핑몰 · 쇼핑몰 화면 오류 → FAILED · LOOKUP_ERROR,
  연결 토큰으로 로그인되지 않음 → NEEDS_AUTH · SESSION_EXPIRED. Spring 이 명령 토큰을 받지 않으면 CommandTokenRejected
"""

from contextlib import suppress
from pathlib import Path
from uuid import UUID

import httpx

from app.models.executor import ResultErrorCode, ResultStatus
from executor.session import LoginResult, MallSession
from executor.spring import LoginFailed, fetch_mall_token, lookup_error


async def open_mall(spring: httpx.AsyncClient, command_id: UUID, command_token: str,
                    mall_urls: dict[str, str], work_dir: Path) -> MallSession:
    """그 쇼핑몰에 로그인한 브라우저를 돌려준다. 실패하면 브라우저를 닫고 LoginFailed.

    브라우저를 띄우지 못한 오류(Playwright)는 바꾸지 않고 올린다. 실행기 자체의 문제라 부르는 쪽이 처리한다.
    """
    token = await fetch_mall_token(spring, command_id, command_token)
    mall_url = mall_urls.get(token.mall_key)
    if mall_url is None:
        raise lookup_error(f"모르는 쇼핑몰: {token.mall_key}")
    session = MallSession(mall_url, work_dir)
    try:
        await session.start()
        result = await session.login(token.access_token)
    except BaseException:
        await session.close()
        raise
    if result == LoginResult.OK:
        return session
    failure = (LoginFailed(ResultStatus.NEEDS_AUTH, ResultErrorCode.SESSION_EXPIRED)
               if result == LoginResult.SESSION_EXPIRED else lookup_error("쇼핑몰 로그인 화면 오류"))
    with suppress(Exception):                   # 닫다 난 오류가 로그인 실패(사장님에게 알릴 이유)를 가리지 않게
        await session.close()
    raise failure
