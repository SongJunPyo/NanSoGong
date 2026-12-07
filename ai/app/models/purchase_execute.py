"""주문서 만들기 AI 작업(PURCHASE_EXECUTE) 계약 (#40 · #408). 예시 JSON: contracts/purchase-execute/"""

from uuid import UUID

from pydantic import AwareDatetime, ConfigDict, Field

from app.models.base import CamelModel
from app.models.executor import ExecutorCommand


class PurchaseExecuteJobInput(CamelModel):
    """작업 입력. 실행기에 보낸 CREATE_CHECKOUT 명령의 번호만 있다 (명령 본문 · 토큰은 토큰 API 로 받는다)."""

    command_id: UUID


class CommandToken(CamelModel):
    """GET /internal/ai-jobs/{jobId}/commands/{commandId}/token 응답. 토큰 원문은 메모리에만 둔다.

    command 는 실행기에 보낸 명령 그대로다. 이 API 는 조회 · 검색 명령에도 쓰므로 명령 종류는 쓰는 쪽이 확인한다.
    """

    # 응답 모양이 틀려도 검사 오류 메시지에 입력값(토큰 원문)을 넣지 않는다 (워커가 오류를 로그에 남긴다)
    model_config = ConfigDict(hide_input_in_errors=True)

    command_id: UUID
    command_token: str = Field(min_length=1, repr=False)     # 로그 · 오류에 찍혀도 보이지 않게
    expires_at: AwareDatetime                                 # 토큰 만료 (명령 expiresAt + 10분)
    command: ExecutorCommand
