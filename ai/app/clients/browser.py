"""AI 워커 → 실행기 브라우저 도구의 HTTP 클라이언트 (#461, contracts/browser-tools/README.md).

- 명령 하나에 클라이언트 하나: 명령 번호 · 명령 전용 토큰 · 실행기 주소를 받는다 (받는 방법은 #408 에서 정한다)
- 인증: X-Command-Token 헤더. 토큰은 예외 메시지 · 로그 · repr 에 넣지 않는다
- 오류 응답(계약의 code)은 BrowserToolError 로 바꾼다. 연결 오류 · 시간 초과 · 계약에 없는 응답은 httpx 예외 그대로 올린다
- 화면 글은 실행기가 가린 뒤 주지만, 모델에 보내기 전에 app/page_text.py 로 한 번 더 가린다 (이 클라이언트는 받은 그대로 돌려준다)
"""

import httpx
from pydantic import ValidationError

from app.models.browser import BrowserAction, BrowserErrorBody, BrowserErrorCode, BrowserRequest, BrowserResponse

COMMAND_TOKEN_HEADER = "X-Command-Token"
# 화면 열기 · 누르기는 몇 초면 끝나지만, 데모 쇼핑몰(Vercel 무료 배포)은 처음 열 때 느릴 수 있다.
# 명령 전체 시간은 계약의 상한(조회 120초 · 주문서 300초)이 따로 막는다
BROWSER_TIMEOUT = httpx.Timeout(10.0, read=30.0)


class BrowserToolError(Exception):
    """실행기가 계약의 오류로 답했다. finished 면 그 명령은 끝났고 더 부를 수 없다."""

    def __init__(self, status: int, code: BrowserErrorCode, finished: bool, message: str = ""):
        super().__init__(f"브라우저 도구 오류 {status} {code.value}")
        self.status = status
        self.code = code
        self.finished = finished
        self.message = message                          # 실행기가 보낸 한 줄 (가린 값). 선택칸 항목 이름이 들 수 있다


class BrowserToolClient:
    def __init__(self, base_url: str, command_id: str, token: str, transport: httpx.BaseTransport | None = None):
        """transport 는 테스트에서 가짜 응답(httpx.MockTransport)을 넣을 때만 쓴다."""
        self._path = f"/commands/{command_id}/browser"
        self._http = httpx.Client(
            base_url=base_url.rstrip("/"),
            headers={COMMAND_TOKEN_HEADER: token},
            timeout=BROWSER_TIMEOUT,
            transport=transport,
        )

    def __repr__(self) -> str:
        return f"BrowserToolClient({self._path})"       # 토큰을 드러내지 않는다

    def close(self) -> None:
        self._http.close()

    def open(self, path: str) -> BrowserResponse:
        return self._send(BrowserRequest(action=BrowserAction.OPEN, path=path))

    def click(self, ref: str) -> BrowserResponse:
        return self._send(BrowserRequest(action=BrowserAction.CLICK, ref=ref))

    def type(self, ref: str, text: str) -> BrowserResponse:
        return self._send(BrowserRequest(action=BrowserAction.TYPE, ref=ref, text=text))

    def read(self) -> BrowserResponse:
        return self._send(BrowserRequest(action=BrowserAction.READ))

    def finish(self) -> BrowserResponse:
        return self._send(BrowserRequest(action=BrowserAction.FINISH))

    def abort(self) -> BrowserResponse:
        """조작을 그만둔다 (#580). 실행기가 명령을 바로 끝내고 FAILED · LOOKUP_ERROR 로 보고한다. 이미 끝났으면 COMMAND_FINISHED."""
        return self._send(BrowserRequest(action=BrowserAction.ABORT))

    def send(self, request: BrowserRequest) -> BrowserResponse:
        """조작 루프가 모델이 고른 행동을 그대로 보낼 때 쓴다."""
        return self._send(request)

    def _send(self, request: BrowserRequest) -> BrowserResponse:
        response = self._http.post(self._path, json=request.model_dump(mode="json"))
        if response.status_code == 200:
            return BrowserResponse.model_validate(response.json())
        try:
            error = BrowserErrorBody.model_validate(response.json())
        except (ValueError, ValidationError):
            response.raise_for_status()                 # 계약에 없는 오류 응답: 상태 코드만 담긴 httpx 예외
            raise                                       # 2xx 인데 200 이 아닌 응답도 계약 밖이다
        raise BrowserToolError(response.status_code, error.code, error.finished, error.message)
