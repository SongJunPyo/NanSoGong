"""브라우저 도구 HTTP API (#462). AI 워커가 명령 전용 토큰으로 부른다 (contracts/browser-tools/README.md).

    POST /commands/{commandId}/browser      헤더 X-Command-Token, 본문 { action, path, ref, text }

- 토큰 확인이 먼저다. 모르는 명령 번호 · 번호 모양이 틀림 · 토큰 없음 · 틀림은 모두 401 INVALID_COMMAND_TOKEN 으로 같게 답한다
  (그 번호의 명령이 있는지 알려 주지 않는다). 토큰 오류는 행동 횟수에 넣지 않는다
- 본문 모양이 틀리면 400 INVALID_ACTION (한 번으로 센다)
- 처리 · 상태 코드 · 오류 본문은 executor/running.py 가 정한 그대로 내보낸다
- 끝난 명령도 표에 남아 있는 동안은 맞는 토큰에 409 COMMAND_FINISHED 로 답한다. 표에서 지우는 것은 명령 받기 쪽이 한다

토큰은 로그에 남기지 않는다 (요청 헤더를 찍지 않는다). API 문서 화면(/docs)은 끈다: 내부에서만 부르는 서비스다.
"""

from uuid import UUID

from fastapi import FastAPI, Request
from fastapi.responses import JSONResponse

from app.models.browser import BrowserErrorCode, BrowserRequest
from executor.running import RunningCommand, ToolError

TOKEN_HEADER = "X-Command-Token"
MAX_BODY_BYTES = 10_000                         # 요청 본문은 짧다 (text 는 100자까지). 더 크면 모양이 틀린 요청으로 본다


class RunningCommands:
    """실행 중인 명령 표 (명령 번호 → RunningCommand). 실행기 메모리에만 있다."""

    def __init__(self) -> None:
        self._by_id: dict[UUID, RunningCommand] = {}

    def add(self, running: RunningCommand) -> None:
        command_id = running.command.command_id
        if command_id in self._by_id:
            raise ValueError(f"이미 실행 중인 명령입니다: {command_id}")
        self._by_id[command_id] = running

    def get(self, command_id: UUID) -> RunningCommand | None:
        return self._by_id.get(command_id)

    def remove(self, command_id: UUID) -> None:
        self._by_id.pop(command_id, None)


def create_app(commands: RunningCommands) -> FastAPI:
    app = FastAPI(title="nansogong-executor", docs_url=None, redoc_url=None, openapi_url=None)

    @app.post("/commands/{command_id}/browser")
    async def browser(command_id: str, request: Request) -> JSONResponse:
        running = _authorized(commands, command_id, request.headers.get(TOKEN_HEADER))
        if running is None:
            return _error(ToolError(BrowserErrorCode.INVALID_COMMAND_TOKEN))
        try:
            action = await _read_action(request)
            if action is None:
                await running.reject_invalid()
            response = await running.handle(action)
        except ToolError as error:
            return _error(error)
        return JSONResponse(response.model_dump(mode="json"))

    return app


def _authorized(commands: RunningCommands, command_id: str, token: str | None) -> RunningCommand | None:
    try:
        running = commands.get(UUID(command_id))
    except ValueError:
        return None
    return running if running is not None and running.token_matches(token) else None


async def _read_action(request: Request) -> BrowserRequest | None:
    """본문을 계약 모양으로 읽는다. JSON 이 아니거나 모양이 틀리면 None."""
    try:
        body = await request.body()
        if len(body) > MAX_BODY_BYTES:
            return None
        return BrowserRequest.model_validate_json(body)
    except ValueError:                          # JSON 오류 · 모양 오류(ValidationError)
        return None


def _error(error: ToolError) -> JSONResponse:
    return JSONResponse({"code": error.code.value, "message": error.message, "finished": error.finished},
                        status_code=error.status)
