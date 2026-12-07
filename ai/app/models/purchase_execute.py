"""주문서 만들기 AI 작업(PURCHASE_EXECUTE) 계약 (#40 · #408). 예시 JSON: contracts/purchase-execute/

🚨 가정: 모양은 #408 에 제안한 것이다 (Spring 답 전). 바뀌면 계약 README 부터 고친다.
"""

from uuid import UUID

from pydantic import AwareDatetime, ConfigDict, Field

from app.models.base import CamelModel
from app.models.executor import CreateCheckoutCommand


class PurchaseExecuteJobInput(CamelModel):
    """작업 입력. 실행기에 보낸 CREATE_CHECKOUT 명령 그대로다 (토큰은 없다)."""

    command: CreateCheckoutCommand


class CommandToken(CamelModel):
    """GET /internal/ai-jobs/{jobId}/commands/{commandId}/token 응답. 토큰 원문은 메모리에만 둔다."""

    # 응답 모양이 틀려도 검사 오류 메시지에 입력값(토큰 원문)을 넣지 않는다 (워커가 오류를 로그에 남긴다)
    model_config = ConfigDict(hide_input_in_errors=True)

    command_id: UUID
    command_token: str = Field(min_length=1, repr=False)     # 로그 · 오류에 찍혀도 보이지 않게
    expires_at: AwareDatetime                                 # 토큰 만료 (명령 expiresAt + 10분)
