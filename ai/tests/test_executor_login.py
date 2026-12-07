"""명령 시작 로그인: 연결 토큰의 쇼핑몰 고르기(new_session) → 브라우저 로그인(log_in) (#462 · #465).

쇼핑몰은 가짜 쇼핑몰 서버(tests/fake_mall_site.py)다. 실제 Chromium 을 띄운다.
Playwright 나 Chromium 이 없으면 건너뛴다 (CI 는 ai.yml 이 Chromium 을 설치해 돌린다).
"""

import pytest

pytest.importorskip("playwright")

from playwright.async_api import Error as PlaywrightError  # noqa: E402

from app.models.executor import ResultErrorCode, ResultStatus  # noqa: E402
from executor.login import log_in, new_session  # noqa: E402
from executor.session import PROFILE_PREFIX  # noqa: E402
from executor.spring import LoginFailed, MallToken  # noqa: E402
from tests.fake_mall_site import GOOD_TOKEN, LOGIN_PAGE, FakeSite, run  # noqa: E402

MAIN_PAGE = "<!doctype html><title>새벽곳간</title><main><h1>오늘의 추천</h1></main>"


@pytest.fixture
def mall():
    site = FakeSite({"/connect/session": LOGIN_PAGE, "/main": MAIN_PAGE})
    yield site
    site.close()


def mall_token(mall_key: str, access_token: str) -> MallToken:
    return MallToken.model_validate({
        "commandId": "3f2c1a7e-0b6d-4c39-9a51-6d2f8e4b1c01", "mallKey": mall_key, "accessToken": access_token,
        "expiresAt": "2026-12-07T10:10:00Z", "commandStoreId": 1, "commandType": "LOOKUP_PRODUCT",
        "commandExpiresAt": "2026-12-07T10:10:00Z",
    })


def open_with(token: MallToken, mall_urls: dict[str, str], work_dir):
    """new_session → log_in 하고 로그인된 주소를 돌려준다. 성공 · 실패 모두 브라우저를 닫는다 (명령 받기와 같은 순서)."""
    async def scenario():
        session = new_session(token, mall_urls, work_dir)
        try:
            await log_in(session, token)
            return session.page.url
        finally:
            await session.close()
    try:
        return run(scenario())
    except PlaywrightError:
        pytest.skip("Chromium 을 띄울 수 없어 건너뜀 (playwright install chromium 필요)")


def failure_of(token, mall_urls, work_dir) -> LoginFailed:
    with pytest.raises(LoginFailed) as caught:
        open_with(token, mall_urls, work_dir)
    return caught.value


def profiles(work_dir) -> list:
    return list(work_dir.glob(f"{PROFILE_PREFIX}*"))


def test_opens_the_mall_of_the_token_and_logs_in(mall, tmp_path):
    other = FakeSite()                                      # mallKey 가 다른 쇼핑몰은 열지 않는다
    try:
        url = open_with(mall_token("saebyeok", GOOD_TOKEN), {"saebyeok": mall.url, "hanbaguni": other.url}, tmp_path)
    finally:
        other.close()

    assert url == f"{mall.url}/main"
    assert other.hits == []
    assert profiles(tmp_path) == []                         # 닫으면 브라우저 저장 폴더가 지워진다


def test_token_not_accepted_by_mall_is_session_expired(mall, tmp_path):
    failure = failure_of(mall_token("saebyeok", "expired-connect-token"), {"saebyeok": mall.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.NEEDS_AUTH, ResultErrorCode.SESSION_EXPIRED)
    assert profiles(tmp_path) == []


def test_unknown_mall_key_is_lookup_error_without_browser(mall, tmp_path):
    failure = failure_of(mall_token("coupang", GOOD_TOKEN), {"saebyeok": mall.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)
    assert mall.hits == []
    assert profiles(tmp_path) == []


def test_mall_down_is_lookup_error(tmp_path):
    down = FakeSite()
    down.close()                                            # 포트만 받아 두고 서버를 끈다

    failure = failure_of(mall_token("saebyeok", GOOD_TOKEN), {"saebyeok": down.url}, tmp_path)

    assert (failure.status, failure.code) == (ResultStatus.FAILED, ResultErrorCode.LOOKUP_ERROR)
    assert profiles(tmp_path) == []
