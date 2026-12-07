"""실행기 HTTP API (#462). 모두 명령 전용 토큰(X-Command-Token)으로 부른다.

    POST /commands                          Spring 이 명령을 보낸다. 본문은 계약 명령 (contracts/executor/README.md 명령 받기)
    POST /commands/{commandId}/browser      AI 워커의 브라우저 도구. 본문 { action, path, ref, text } (contracts/browser-tools/README.md)
    GET  /health                            상태 확인 (토큰 없음)

명령 받기: 본문이 명령 모양이 아니면 400 INVALID_COMMAND. 그 뒤 확인 · 처리는 executor/receiver.py 가 정한다.
202 는 본문 없이, 오류는 { code, message } 로 답한다.

브라우저 도구:

- 토큰 확인이 먼저다. 모르는 명령 번호 · 번호 모양이 틀림 · 토큰 없음 · 틀림은 모두 401 INVALID_COMMAND_TOKEN 으로 같게 답한다
  (그 번호의 명령이 있는지 알려 주지 않는다). 토큰 오류는 행동 횟수에 넣지 않는다
- 본문 모양이 틀리면 400 INVALID_ACTION (한 번으로 센다)
- 처리 · 상태 코드 · 오류 본문은 executor/running.py 가 정한 그대로 내보낸다
- 끝난 명령도 표에 남아 있는 동안은 맞는 토큰에 409 COMMAND_FINISHED 로 답한다. 표에서 지우는 것은 명령 받기 쪽이 한다

토큰은 로그에 남기지 않는다 (요청 헤더를 찍지 않는다). API 문서 화면(/docs)은 끈다: 내부에서만 부르는 서비스다.
"""

from typing import TYPE_CHECKING
from uuid import UUID

from fastapi import FastAPI, Request, Response
from fastapi.responses import JSONResponse

from app.models.browser import BrowserErrorCode, BrowserRequest
from app.models.executor import COMMAND_ADAPTER
from executor.running import RunningCommand, ToolError

if TYPE_CHECKING:                               # receiver 가 이 파일의 RunningCommands 를 가져다 쓴다 (서로 부르지 않게)
    from executor.receiver import CommandReceiver

TOKEN_HEADER = "X-Command-Token"
MAX_BODY_BYTES = 10_000                         # 요청 본문은 짧다 (text 는 100자까지). 더 크면 모양이 틀린 요청으로 본다
MAX_COMMAND_BYTES = 100_000                     # 명령 본문. 주문서 명령은 품목이 여럿이라 더 길다
COMMAND_MESSAGES = {                            # 개발자용 한 줄 (명령 받기 오류)
    "INVALID_COMMAND": "명령 모양이 계약과 다릅니다",
    "COMMAND_CONFLICT": "같은 commandId 로 다른 내용의 명령이 왔습니다",
    "INVALID_COMMAND_TOKEN": "명령 토큰을 확인할 수 없습니다",
    "EXECUTOR_BUSY": "다른 명령을 처리하고 있습니다",
    "SPRING_UNAVAILABLE": "명령을 확인하지 못했습니다 (Spring 응답 없음)",
}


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


def create_app(commands: RunningCommands, receiver: "CommandReceiver | None" = None, lifespan=None) -> FastAPI:
    """receiver 가 없으면 브라우저 도구만 연다 (브라우저 도구 테스트). 있으면 commands 는 receiver.running 이다.
    lifespan 은 시작 · 종료 때 할 일 (executor/serve.py)."""
    app = FastAPI(title="nansogong-executor", docs_url=None, redoc_url=None, openapi_url=None, lifespan=lifespan)

    @app.get("/health")
    async def health() -> dict[str, str]:
        """요청을 받을 수 있으면 UP. docker 헬스체크 · 배포 확인에 쓴다 (AI 서비스 /health 와 같은 모양)."""
        return {"status": "UP"}

    if receiver is not None:
        @app.post("/commands")
        async def receive(request: Request) -> Response:
            body = await request.body()
            try:
                if len(body) > MAX_COMMAND_BYTES:
                    raise ValueError("본문이 너무 깁니다")
                command = COMMAND_ADAPTER.validate_json(body)
            except ValueError:                  # JSON 오류 · 모양 오류(ValidationError)
                return _command_error(400, "INVALID_COMMAND")
            token = request.headers.get(TOKEN_HEADER)
            if not token:
                return _command_error(401, "INVALID_COMMAND_TOKEN")
            reply = await receiver.receive(command, token)
            return Response(status_code=202) if reply.code is None else _command_error(reply.status, reply.code)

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


def _command_error(status: int, code: str) -> JSONResponse:
    return JSONResponse({"code": code, "message": COMMAND_MESSAGES[code]}, status_code=status)


def _error(error: ToolError) -> JSONResponse:
    return JSONResponse({"code": error.code.value, "message": error.message, "finished": error.finished},
                        status_code=error.status)
