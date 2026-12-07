"""contracts/purchase-execute/ 예시 JSON 으로 주문서 만들기 AI 작업 계약을 확인한다 (#40 · #408).

예시를 모델로 읽은 뒤 다시 내보낸 결과가 예시와 완전히 같아야 한다 (칸 이름 · 값 모양이 한쪽만 바뀌면 실패한다).
"""

import json
from pathlib import Path

import pytest
from pydantic import ValidationError

from app.models.purchase_execute import CommandToken, PurchaseExecuteJobInput

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts"


def load(name: str, folder: str = "purchase-execute") -> dict:
    return json.loads((CONTRACTS / folder / name).read_text(encoding="utf-8"))


def test_job_input_round_trips_and_carries_the_executor_command():
    example = load("job.input.json")

    job_input = PurchaseExecuteJobInput.model_validate(example)

    assert job_input.model_dump(mode="json") == example
    # 실행기에 보낸 명령과 같은 모양이다 (두 예시가 따로 바뀌지 않게)
    assert example["command"] == load("command.create-checkout.json", "executor")


@pytest.mark.parametrize("name", ["command.lookup-product.json"])
def test_job_input_accepts_only_create_checkout(name):
    with pytest.raises(ValidationError):
        PurchaseExecuteJobInput.model_validate({"command": load(name, "executor")})


def test_job_input_has_no_token_field():
    example = load("job.input.json")
    with_token = example | {"commandToken": "x"}

    assert "commandToken" not in json.dumps(example)
    # 모르는 칸은 버린다: 실수로 토큰이 와도 작업 입력 모델에는 남지 않는다
    assert "commandToken" not in PurchaseExecuteJobInput.model_validate(with_token).model_dump_json()


def test_command_token_round_trips_and_hides_token_in_repr():
    example = load("command-token.response.json")

    token = CommandToken.model_validate(example)

    assert token.model_dump(mode="json") == example
    assert example["commandToken"] not in repr(token)


@pytest.mark.parametrize("change", [
    {"commandToken": ""},
    {"expiresAt": "2026-11-30T10:25:00"},                   # 오프셋 없는 시각
    {"commandId": "not-a-uuid"},
], ids=["empty-token", "naive-time", "bad-id"])
def test_command_token_rejects_bad_values(change):
    with pytest.raises(ValidationError):
        CommandToken.model_validate(load("command-token.response.json") | change)
