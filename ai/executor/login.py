"""명령 시작 로그인 (#462 · #465). Spring 에서 받은 연결 토큰으로 그 쇼핑몰을 브라우저로 열고 로그인한다.

- 연결 토큰은 명령을 확인할 때 받는다 (executor/spring.py fetch_mall_token, executor/receiver.py)
- new_session: 연결 토큰 응답의 mallKey 로 쇼핑몰을 고르고 브라우저 객체를 만든다 (아직 띄우지 않는다).
  명령에는 쇼핑몰 칸이 없다. mall_urls = mallKey → 쇼핑몰 주소
- log_in: 브라우저를 띄우고 로그인한다. 명령 받기는 202 를 답한 뒤 뒤에서 부른다
- 실패는 LoginFailed. 모르는 쇼핑몰 · 쇼핑몰 화면 오류 → FAILED · LOOKUP_ERROR,
  연결 토큰으로 로그인되지 않음 → NEEDS_AUTH · SESSION_EXPIRED
브라우저를 닫는 것은 부르는 쪽이 한다 (실패해도 닫는다).
"""

from pathlib import Path

from app.models.executor import ResultErrorCode, ResultStatus
from executor.session import LoginResult, MallSession
from executor.spring import LoginFailed, MallToken, lookup_error


def new_session(token: MallToken, mall_urls: dict[str, str], work_dir: Path) -> MallSession:
    """그 쇼핑몰의 브라우저 객체. 모르는 쇼핑몰이면 LoginFailed(LOOKUP_ERROR)."""
    mall_url = mall_urls.get(token.mall_key)
    if mall_url is None:
        raise lookup_error(f"모르는 쇼핑몰: {token.mall_key}")
    return MallSession(mall_url, work_dir)


async def log_in(session: MallSession, token: MallToken) -> None:
    """브라우저를 띄우고 연결 토큰으로 로그인한다. 실패하면 LoginFailed.

    브라우저를 띄우지 못한 오류(Playwright)는 바꾸지 않고 올린다. 실행기 자체의 문제라 부르는 쪽이 처리한다.
    """
    await session.start()
    result = await session.login(token.access_token)
    if result == LoginResult.SESSION_EXPIRED:
        raise LoginFailed(ResultStatus.NEEDS_AUTH, ResultErrorCode.SESSION_EXPIRED)
    if result != LoginResult.OK:
        raise lookup_error("쇼핑몰 로그인 화면 오류")
