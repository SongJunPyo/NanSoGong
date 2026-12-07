"""contracts/purchase-execute/ 예시 JSON 으로 주문서 만들기 AI 작업 계약을 확인한다 (#40 · #408).

예시를 모델로 읽은 뒤 다시 내보낸 결과가 예시와 완전히 같아야 한다 (칸 이름 · 값 모양이 한쪽만 바뀌면 실패한다).
"""

import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.executor import CreateCheckoutCommand, LookupProductCommand
from app.models.purchase_execute import CommandToken, PurchaseExecuteJobInput

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"


def load(name: str, folder: str = "purchase-execute") -> dict:
    return json.loads((CONTRACTS / folder / name).read_text(encoding="utf-8"))


def test_job_params_round_trip_and_hold_only_the_command_id():
    example = load("job.params.json")

    job_input = PurchaseExecuteJobInput.model_validate(example)

    assert job_input.model_dump(mode="json") == example
    assert set(example) == {"commandId"}                            # 명령 본문 · 토큰은 작업 저장소에 남기지 않는다
    assert example["commandId"] == load("command.create-checkout.json", "executor")["commandId"]


@pytest.mark.parametrize("job_input", [{}, {"commandId": "not-a-uuid"}], ids=["empty", "bad-id"])
def test_job_params_need_a_command_id(job_input):
    with pytest.raises(ValidationError):
        PurchaseExecuteJobInput.model_validate(job_input)


def test_token_response_round_trips_with_the_command_and_hides_token_in_repr():
    example = load("token.response.json")

    token = CommandToken.model_validate(example)

    assert token.model_dump(mode="json") == example
    assert isinstance(token.command, CreateCheckoutCommand)
    # 실행기에 보낸 명령과 같은 모양이다 (두 예시가 따로 바뀌지 않게)
    assert example["command"] == load("command.create-checkout.json", "executor")
    assert example["commandToken"] not in repr(token)


def test_token_response_accepts_other_command_types():
    # 같은 토큰 API 를 조회 · 검색 명령에도 쓴다. 주문서 명령인지는 쓰는 쪽(주문서 만들기 작업)이 확인한다
    lookup = load("command.lookup-product.json", "executor")

    token = CommandToken.model_validate(load("token.response.json") | {"commandId": lookup["commandId"], "command": lookup})

    assert isinstance(token.command, LookupProductCommand)


@pytest.mark.parametrize("change", [
    {"commandToken": ""},
    {"expiresAt": "2026-11-30T10:25:00"},                   # 오프셋 없는 시각
    {"commandId": "not-a-uuid"},
    {"command": None},
], ids=["empty-token", "naive-time", "bad-id", "no-command"])
def test_token_response_rejects_bad_values(change):
    with pytest.raises(ValidationError):
        CommandToken.model_validate(load("token.response.json") | change)
