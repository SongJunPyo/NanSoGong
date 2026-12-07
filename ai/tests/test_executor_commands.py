"""실행기 명령 기록: 같은 명령 재전송 · 만료 규칙 (#462, contracts/executor/README.md)."""

import json
from datetime import datetime, timedelta
from pathlib import Path

import pytest

from app.models.executor import COMMAND_ADAPTER, RESULT_ADAPTER, ResultErrorCode, ResultStatus
from executor.commands import CommandLog, Receipt, failed_result

CONTRACTS = Path(__file__).resolve().parents[2] / "contracts" / "executor"
MICRO = timedelta(microseconds=1)


def example(name: str) -> dict:
    return json.loads((CONTRACTS / name).read_text(encoding="utf-8"))


def checkout_command(**changes):
    return COMMAND_ADAPTER.validate_python(example("command.create-checkout.json") | changes)


def lookup_command(**changes):
    return COMMAND_ADAPTER.validate_python(example("command.lookup-product.json") | changes)


def checkout_succeeded():
    """계약 예시의 주문서 결과 (commandId 가 주문서 명령 예시와 같다)."""
    return RESULT_ADAPTER.validate_python(example("result.create-checkout.succeeded.json"))


def needs_auth(command, now):
    return RESULT_ADAPTER.validate_python(
        {"commandId": command.command_id, "storeId": command.store_id, "type": command.type,
         "status": "NEEDS_AUTH", "errorCode": "SESSION_EXPIRED", "finishedAt": now, "data": None}
    )


CHECKOUT = checkout_command()
LOOKUP = lookup_command()
NOW = CHECKOUT.issued_at + timedelta(seconds=5)             # 명령을 받은 때 (만료 전)


# ---------- 새 명령 · 만료 ----------


def test_new_command_starts():
    assert CommandLog().receive(CHECKOUT, NOW).receipt == Receipt.START


def test_command_one_moment_before_expiry_starts():
    assert CommandLog().receive(LOOKUP, LOOKUP.expires_at - MICRO).receipt == Receipt.START


@pytest.mark.parametrize("late", [timedelta(0), MICRO, timedelta(hours=1)])
def test_expired_command_is_not_processed(late):
    log = CommandLog()
    now = CHECKOUT.expires_at + late                        # 만료 시각과 정확히 같은 때도 만료다

    decision = log.receive(CHECKOUT, now)

    assert decision.receipt == Receipt.EXPIRED
    result = decision.result
    assert (result.status, result.error_code, result.data) == (ResultStatus.FAILED, ResultErrorCode.EXPIRED, None)
    assert (result.command_id, result.store_id, result.type) == (CHECKOUT.command_id, CHECKOUT.store_id, CHECKOUT.type)
    assert result.finished_at == now
    # 만료된 명령은 기록하지 않는다: 다시 와도 처리 중이 아니라 만료다
    assert log.receive(CHECKOUT, now).receipt == Receipt.EXPIRED


def test_time_without_zone_is_rejected():
    with pytest.raises(ValueError):
        CommandLog().receive(LOOKUP, datetime(2026, 11, 30, 10, 0))


# ---------- 같은 명령 재전송 ----------


def test_successful_checkout_is_replayed_not_recreated():
    log = CommandLog()
    assert log.receive(CHECKOUT, NOW).receipt == Receipt.START
    first = checkout_succeeded()
    log.finish(first)

    for _ in range(2):                                      # 몇 번 다시 와도 같은 주문서다
        decision = log.receive(checkout_command(), NOW + timedelta(seconds=30))
        assert decision.receipt == Receipt.REPLAY
        assert decision.result == first


def test_failed_checkout_is_processed_again():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    log.finish(failed_result(CHECKOUT, ResultErrorCode.SCOPE_MISMATCH, NOW))

    assert log.receive(CHECKOUT, NOW + timedelta(seconds=30)).receipt == Receipt.START


def test_checkout_waiting_for_auth_is_processed_again():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    log.finish(needs_auth(CHECKOUT, NOW))

    assert log.receive(CHECKOUT, NOW + timedelta(seconds=30)).receipt == Receipt.START


def test_lookup_is_processed_every_time():
    log = CommandLog()
    for _ in range(2):
        assert log.receive(LOOKUP, NOW).receipt == Receipt.START
        log.finish(failed_result(LOOKUP, ResultErrorCode.LOOKUP_ERROR, NOW))


def test_command_in_progress_is_not_started_twice():
    log = CommandLog()
    log.receive(LOOKUP, NOW)

    assert log.receive(lookup_command(), NOW).receipt == Receipt.IN_PROGRESS
    # 처리 중에는 만료 시각이 지나도 만료로 답하지 않는다 (끝나면 결과가 간다)
    assert log.receive(LOOKUP, LOOKUP.expires_at).receipt == Receipt.IN_PROGRESS


def test_same_id_with_different_content_is_conflict():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    changed = example("command.create-checkout.json")
    changed["payload"]["maxTotalAmount"] += 1

    assert log.receive(COMMAND_ADAPTER.validate_python(changed), NOW).receipt == Receipt.CONFLICT

    log.finish(checkout_succeeded())                        # 성공한 뒤에도 다른 내용은 받지 않는다
    assert log.receive(COMMAND_ADAPTER.validate_python(changed), NOW).receipt == Receipt.CONFLICT


# ---------- 성공한 주문서 기록을 지우는 때 ----------


def test_successful_checkout_is_replayed_after_command_expiry():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    first = checkout_succeeded()
    log.finish(first)
    still_payable = first.data.checkout_expires_at - MICRO   # 명령은 만료됐지만 주문서는 아직 결제할 수 있다
    assert CHECKOUT.is_expired(still_payable)

    decision = log.receive(CHECKOUT, still_payable)

    assert (decision.receipt, decision.result) == (Receipt.REPLAY, first)


def test_checkout_record_is_forgotten_when_checkout_expires():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    first = checkout_succeeded()
    log.finish(first)

    decision = log.receive(CHECKOUT, first.data.checkout_expires_at)

    assert decision.receipt == Receipt.EXPIRED
    assert decision.result.error_code == ResultErrorCode.EXPIRED


def test_unexpired_command_keeps_record_even_if_checkout_expired():
    # 명령 만료가 주문서 만료보다 늦은 경우: 명령이 살아 있는 동안은 같은 주문서를 돌려준다 (새로 만들지 않는다)
    long_lived = checkout_command(expiresAt="2026-11-30T12:00:00+09:00")
    log = CommandLog()
    log.receive(long_lived, NOW)
    first = checkout_succeeded()
    log.finish(first)

    decision = log.receive(long_lived, first.data.checkout_expires_at + timedelta(minutes=1))

    assert (decision.receipt, decision.result) == (Receipt.REPLAY, first)


# ---------- finish 를 잘못 부른 경우 ----------


def test_finish_without_receive_is_rejected():
    with pytest.raises(ValueError):
        CommandLog().finish(checkout_succeeded())


def test_finish_twice_is_rejected():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    log.finish(checkout_succeeded())

    with pytest.raises(ValueError):
        log.finish(checkout_succeeded())


def test_result_of_another_store_is_rejected():
    log = CommandLog()
    log.receive(CHECKOUT, NOW)
    other_store = example("result.create-checkout.succeeded.json") | {"storeId": 2}

    with pytest.raises(ValueError):
        log.finish(RESULT_ADAPTER.validate_python(other_store))
    # 거절한 결과로 기록이 바뀌지 않는다: 여전히 처리 중이다
    assert log.receive(CHECKOUT, NOW).receipt == Receipt.IN_PROGRESS


def test_failed_result_rejects_code_not_allowed_for_command():
    with pytest.raises(ValueError):
        failed_result(LOOKUP, ResultErrorCode.SCOPE_MISMATCH, NOW)      # 조회 명령에는 SCOPE_MISMATCH 가 없다
