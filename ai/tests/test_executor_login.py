"""명령 시작 로그인: 연결 토큰 받기 → 쇼핑몰 고르기 → 브라우저 로그인 (#462 · #465).

Spring 은 httpx.MockTransport, 쇼핑몰은 가짜 쇼핑몰 서버(tests/fake_mall_site.py)다. 실제 Chromium 을 띄운다.
Playwright 나 Chromium 이 없으면 건너뛴다 (CI 에는 Chromium 이 없다 → 내 PC 에서만 돈다).
"""

from uuid import UUID

import httpx
import pytest

pytest.importorskip("playwright")

from playwright.async_api import Error as PlaywrightError  # noqa: E402

from app.models.executor import ResultErrorCode, ResultStatus  # noqa: E402
from executor.login import open_mall  # noqa: E402
from executor.session import PROFILE_PREFIX  # noqa: E402
from executor.spring import LoginFailed  # noqa: E402
from tests.fake_mall_site import GOOD_TOKEN, LOGIN_PAGE, FakeSite, run  # noqa: E402

COMMAND_ID = UUID("3f2c1a7e-0b6d-4c39-9a51-6d2f8e4b1c01")
MAIN_PAGE = "<!doctype html><title>새벽곳간</title><main><h1>오늘의 추천</h1></main>"


@pytest.fixture
def mall():
    site = FakeSite({"/connect/session": LOGIN_PAGE, "/main": MAIN_PAGE})
    yield site
    site.close()


def spring_giving(mall_key: str, access_token: str) -> httpx.AsyncClient:
    body = {"commandId": str(COMMAND_ID), "mallKey": mall_key, "accessToken": access_token,
            "expiresAt": "2026-12-07T10:10:00Z"}
    return httpx.AsyncClient(base_url="http://spring",
                             transport=httpx.MockTransport(lambda request: httpx.Response(200, json=body)))


def open_with(spring: httpx.AsyncClient, mall_urls: dict[str, str], work_dir):
    """open_mall 을 부르고 (로그인된 주소, 없으면 None) 을 돌려준다. 열린 브라우저는 닫는다."""
    async def scenario():
        async with spring:
            session = await open_mall(spring, COMMAND_ID, "command-token", mall_urls, work_dir)
        try:
            return session.page.url
        finally:
            await session.close()
    try:
        return run(scenario())
    except PlaywrightError:
        pytest.skip("Chromium 을 띄울 수 없어 건너뜀 (playwright install chromium 필요)")


def failure_of(spring, mall_urls, work_dir) -> LoginFailed:
    with pytest.raises(LoginFailed) as caught:
        open_with(spring, mall_urls, work_dir)
    return caught.value


def profiles(work_dir) -> list:
    return list(work_dir.glob(f"{PROFILE_PREFIX}*"))


def test_opens_the_mall_of_the_token_and_logs_in(mall, tmp_path):
    other = FakeSite()                                      # mallKey 가 다른 쇼핑몰은 열지 않는다
    try:
        url = open_with(spring_giving("saebyeok", GOOD_TOKEN), {"saebyeok": mall.url, "hanbaguni": other.url}, tmp_path)
    finally:
        other.close()

    assert url == f"{mall.url}/main"
    assert other.hits == []
    assert profiles(tmp_path) == []                         # 닫으면 브라우저 저장 폴더가 지워진다


def test_token_not_accepted_by_mall_is_session_expired(mall, tmp_path):
    failure = failure_of(spring_giving("saebyeok", "expired-connect-token"), {"saebyeok": mall.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.NEEDS_AUTH, ResultErrorCode.SESSION_EXPIRED)
    assert profiles(tmp_path) == []


def test_unknown_mall_key_is_lookup_error_without_browser(mall, tmp_path):
    failure = failure_of(spring_giving("coupang", GOOD_TOKEN), {"saebyeok": mall.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)
    assert mall.hits == []
    assert profiles(tmp_path) == []


def test_mall_down_is_lookup_error(tmp_path):
    down = FakeSite()
    down.close()                                            # 포트만 받아 두고 서버를 끈다

    failure = failure_of(spring_giving("saebyeok", GOOD_TOKEN), {"saebyeok": down.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)
    assert profiles(tmp_path) == []


def test_needs_auth_from_spring_opens_no_browser(mall, tmp_path):
    spring = httpx.AsyncClient(base_url="http://spring", transport=httpx.MockTransport(
        lambda request: httpx.Response(409, json={"code": "MALL_AUTH_REQUIRED", "message": "x"})))

    failure = failure_of(spring, {"saebyeok": mall.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.NEEDS_AUTH, ResultErrorCode.AUTH_REQUIRED)
    assert mall.hits == []
