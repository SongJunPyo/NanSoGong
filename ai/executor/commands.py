"""실행기가 받은 명령의 처리 기록 (#462). contracts/executor/README.md 의 "같은 명령 재전송" · 만료 규칙.

실행기는 DB · Redis 에 닿지 않아 기록을 메모리에 둔다 (docs/rules/architecture.md 상태 저장 위치).
기억하는 것은 처리 중인 명령과 성공한 주문서 결과뿐이고, 실행기를 다시 띄우면 사라진다.

receive(command, now) 가 정하는 것
- START: 처리한다. 새 명령, 조회 명령의 재전송(매번 새로), 처음이 실패 · 인증 대기였던 주문서 명령의 재전송
- REPLAY: 성공한 주문서 명령이 다시 왔다. 새로 만들지 않고 저장한 결과를 다시 보낸다 (사장님에게 링크가 둘 가지 않게)
- EXPIRED: expiresAt 이 지났다. 처리하지 않고 FAILED · EXPIRED 결과를 보낸다
- IN_PROGRESS · CONFLICT: 아래 가정
처리가 끝나면 finish(result) 로 알린다.

🚨 가정 (계약에 없는 경우)
- 처리 중인 명령이 다시 오면 새로 시작하지 않는다 (IN_PROGRESS). 끝나면 결과가 한 번 간다
- 기억하고 있는 commandId 에 다른 내용이 오면 처리하지 않는다 (CONFLICT). 계약은 그런 명령을 보내지 않는다고만 정한다
- 성공한 주문서 명령은 만료 뒤에 다시 와도 같은 주문서를 돌려준다. EXPIRED(FAILED)는 "주문서를 만들지 않았다"는 뜻이라 사실과 다르다.
  주문서도 만료되면(결제할 수 없다) 기록을 지우고, 그 뒤에는 EXPIRED 로 답한다

한 번에 브라우저 하나(다른 명령을 처리하는 중에 온 명령)는 명령 받기 쪽에서 다룬다.
receive · finish 는 이벤트 루프 하나에서 부른다 (안에 기다리는 곳이 없어 잠금이 필요 없다).
"""

from dataclasses import dataclass
from datetime import datetime
from enum import StrEnum
from uuid import UUID

from app.models.executor import (
    RESULT_ADAPTER,
    CreateCheckoutCommand,
    ExecutorCommand,
    ExecutorResult,
    ResultErrorCode,
    ResultStatus,
)


class Receipt(StrEnum):
    START = "START"                 # 처리한다
    IN_PROGRESS = "IN_PROGRESS"     # 같은 명령을 처리하는 중이다. 새로 시작하지 않는다
    REPLAY = "REPLAY"               # 성공한 주문서 명령이다. 저장한 결과를 다시 보낸다
    EXPIRED = "EXPIRED"             # 만료된 명령이다. 처리하지 않는다
    CONFLICT = "CONFLICT"           # 같은 commandId 에 다른 내용이 왔다. 처리하지 않는다


@dataclass(frozen=True)
class Decision:
    receipt: Receipt
    result: ExecutorResult | None = None        # REPLAY · EXPIRED 일 때 Spring 에 보낼 결과


@dataclass
class _Entry:
    command: ExecutorCommand
    result: ExecutorResult | None = None        # None = 처리 중. 있으면 성공한 주문서 결과


def failed_result(command: ExecutorCommand, code: ResultErrorCode, now: datetime,
                  status: ResultStatus = ResultStatus.FAILED) -> ExecutorResult:
    """data 없이 끝난 결과 (FAILED, 또는 status 로 NEEDS_AUTH). 계약 모델로 검사한다 (그 명령에 올 수 없는 코드면 오류)."""
    return RESULT_ADAPTER.validate_python(
        {
            "commandId": command.command_id,
            "storeId": command.store_id,
            "type": command.type,
            "status": status,
            "errorCode": code,
            "finishedAt": now,
            "data": None,
        }
    )


class CommandLog:
    def __init__(self) -> None:
        self._entries: dict[UUID, _Entry] = {}

    def receive(self, command: ExecutorCommand, now: datetime) -> Decision:
        """받은 명령을 어떻게 할지 정한다. START 면 처리 중으로 적어 둔다 (끝나면 finish 를 꼭 부른다)."""
        self._forget_dead_checkouts(now)
        entry = self._entries.get(command.command_id)
        if entry is not None:
            if entry.command != command:
                return Decision(Receipt.CONFLICT)
            if entry.result is None:
                return Decision(Receipt.IN_PROGRESS)
            return Decision(Receipt.REPLAY, entry.result)
        if command.is_expired(now):
            return Decision(Receipt.EXPIRED, failed_result(command, ResultErrorCode.EXPIRED, now))
        self._entries[command.command_id] = _Entry(command)
        return Decision(Receipt.START)

    def finish(self, result: ExecutorResult) -> None:
        """처리가 끝났다. 성공한 주문서 결과만 남기고, 나머지는 잊는다 (다시 오면 새로 처리한다)."""
        entry = self._entries.get(result.command_id)
        if entry is None or entry.result is not None:
            raise ValueError(f"처리 중이 아닌 명령의 결과입니다: {result.command_id}")
        if (result.type, result.store_id) != (entry.command.type, entry.command.store_id):
            raise ValueError(f"결과의 type · storeId 가 명령과 다릅니다: {result.command_id}")
        if isinstance(entry.command, CreateCheckoutCommand) and result.status == ResultStatus.SUCCEEDED:
            entry.result = result
        else:
            del self._entries[result.command_id]

    def _forget_dead_checkouts(self, now: datetime) -> None:
        """명령도 주문서도 만료된 기록을 지운다 (메모리가 계속 늘지 않게). 처리 중인 명령은 지우지 않는다."""
        dead = [
            command_id
            for command_id, entry in self._entries.items()
            if entry.result is not None
            and entry.command.is_expired(now)
            and now >= entry.result.data.checkout_expires_at
        ]
        for command_id in dead:
            del self._entries[command_id]
