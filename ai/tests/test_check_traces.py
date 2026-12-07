"""추적 개인정보 점검 스크립트 (#475). 가짜 실행 기록만 쓴다 (실제 LangSmith 를 부르지 않는다)."""

from datetime import UTC, datetime

import pytest
from langsmith.schemas import Run

from app.tracing import mask
from scripts.check_traces import check_runs, find_leaks, report

PHONE = "010-1234-5678"
RUN_ID = "11111111-aaaa-bbbb-cccc-222222222222"


def run_with(**fields) -> dict:
    return {"id": RUN_ID, "name": "RECIPE_DRAFT", "tags": ["recipe"], **fields}


# ---------- ① 글 모양 ----------


@pytest.mark.parametrize(
    ("text", "label"),
    [
        (f"거래처 {PHONE}", "[REDACTED_PHONE]"),
        ("연락처 01098765432", "[REDACTED_PHONE]"),
        ("사업자 123-45-67890", "[REDACTED_BIZNO]"),
        ("owner@example.com 으로 보냄", "[REDACTED_EMAIL]"),
        ("키 sk-ant-api03-abcDEF", "[REDACTED_KEY]"),
        ("키 lsv2_pt_abc", "[REDACTED_KEY]"),
        ("Authorization: Bearer abc.def", "Bearer [REDACTED]"),
    ],
)
def test_finds_sensitive_shapes_left_in_text(text, label):
    found = list(find_leaks({"inputs": {"items": [{"memo": text}]}}))

    assert found == [("inputs.items[0].memo", f"글 모양 {label}")]


def test_finds_leaks_outside_inputs_and_outputs():
    # #563 이전 기록은 오류 메시지 · 메타데이터가 마스킹되지 않았고, 이벤트는 지금도 마스킹되지 않는다. 그래서 모두 훑는다
    run = run_with(
        error=f"ValueError: 거래처 {PHONE} 를 읽지 못함",
        extra={"metadata": {"note": f"메모 {PHONE}"}},
        events=[{"name": "error", "message": PHONE}],
    )

    _, found = check_runs([run])

    assert {path for _, path, _ in found} == {"error", "extra.metadata.note", "events[0].message"}


def test_reads_the_fields_of_a_real_langsmith_run_object():
    # 스크립트는 LangSmith 가 돌려준 Run 객체를 model_dump() 로 풀어 넘긴다. 칸 이름이 SDK 와 맞는지 본다
    run = Run(
        id=RUN_ID, trace_id=RUN_ID, name="RECIPE_DRAFT", run_type="chain", start_time=datetime.now(UTC),
        inputs={"memo": PHONE}, outputs={"menuName": "딸기라떼"}, error=f"실패 {PHONE}",
        extra={"metadata": {"note": PHONE}},
    )

    count, found = check_runs([run.model_dump()])

    assert count == 1
    assert [(run_id, path) for run_id, path, _ in found] == [
        (RUN_ID, "inputs.memo"), (RUN_ID, "error"), (RUN_ID, "extra.metadata.note"),
    ]


# ---------- ② 민감 칸 ----------


def test_finds_sensitive_key_whose_value_was_not_removed():
    found = list(find_leaks({"outputs": {"sellerName": "가나다 로스터리", "password": "[REDACTED]"}}))

    assert found == [("outputs.sellerName", "민감 칸이 지워지지 않음")]


# ---------- ③ 의심 칸 ----------


@pytest.mark.parametrize(
    "key",
    ["contactName", "contact_name", "ownerTel", "birthDate", "CONTACT_EMAIL", "receiverNames",
     "username", "birthday", "telephone", "homeAddresses"],          # 붙여 쓴 이름 · 복수형
)
def test_finds_suspect_key_that_is_in_neither_list(key):
    found = list(find_leaks({"inputs": {key: "값"}}))

    assert found == [(f"inputs.{key}", "의심 칸 (마스킹 목록 · 허용 목록에 없음)")]


def test_passes_allowed_keys_and_values_that_are_not_left():
    inputs = {
        "menuName": "딸기라떼", "item_name": "딸기청", "supplierName": "한빛커피유통", "name": "원두",
        "contactName": "",              # 빈 값
        "nameCount": 3,                 # 숫자
        "contactTel": "[REDACTED_PHONE]",   # 글 모양으로 이미 지워진 값
        "renamed": "예",                # 단어 중간의 name 은 보지 않는다
    }

    assert list(find_leaks({"inputs": inputs})) == []


def test_key_that_is_personal_info_is_found_and_hidden_in_the_place():
    found = list(find_leaks({"inputs": {"counts": {PHONE: {"memo": "메모"}, "owner@example.com": 3}}}))

    assert found == [
        ("inputs.counts.[REDACTED_PHONE]", "칸 이름에 지워야 할 글 모양"),
        ("inputs.counts.[REDACTED_EMAIL]", "칸 이름에 지워야 할 글 모양"),
    ]


# ---------- 마스킹과 어긋나지 않는지 ----------


def test_masked_data_has_nothing_to_find():
    leaky = {
        "password": "p", "auth": {"otp": "123456"}, "secret_session": {"a": 1}, "sellerName": "가나다 로스터리",
        "content": f"사장님 {PHONE} / 123-45-67890 / owner@example.com / sk-ant-api03-abc / Bearer abc.def / lsv2_pt_abc",
    }
    assert list(find_leaks({"inputs": leaky}))              # 지우기 전에는 걸린다

    assert list(find_leaks({"inputs": mask(leaky)})) == []


# ---------- 결과 출력 · 종료 코드 ----------


def test_report_shows_run_id_and_place_but_not_the_value(capsys):
    count, found = check_runs([run_with(inputs={"memo": f"거래처 {PHONE}", "contactName": "홍길동"})])

    code = report(count, found)

    out = capsys.readouterr().out
    assert code == 1
    assert RUN_ID in out and "inputs.memo" in out and "inputs.contactName" in out
    assert PHONE not in out and "홍길동" not in out
    assert "실행 1개 검사, 2건" in out


def test_clean_runs_end_with_zero(capsys):
    code = report(*check_runs([run_with(inputs={"menuName": "딸기라떼"}, outputs=None, error=None)]))

    assert code == 0
    assert "실행 1개 검사, 0건" in capsys.readouterr().out


def test_no_runs_is_not_a_pass(capsys):
    code = report(*check_runs([]))

    assert code == 2
    assert "통과가 아닙니다" in capsys.readouterr().out
