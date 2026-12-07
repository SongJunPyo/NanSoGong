"""작업 API (Spring → Python): 내부 토큰 · 접수 중복 · 입력 검증 · 조회 · 취소."""

import json
from pathlib import Path

import pytest
from fastapi.testclient import TestClient
from pydantic import SecretStr

from app.config import Settings, get_settings
from app.jobs.handlers import JOB_INPUTS
from app.jobs.routes import get_registry
from app.models.job import JobType
from app.main import app
from app.security import INTERNAL_TOKEN_HEADER

TOKEN = "s3cret"
AUTH = {INTERNAL_TOKEN_HEADER: TOKEN}


def body(job_id=1, job_type="RECIPE_DRAFT", **job_input):
    return {"jobId": job_id, "jobType": job_type, "workflowKey": f"MENU:{job_id}", "input": job_input or {"menuName": "딸기라떼"}}


@pytest.fixture
def client(registry):
    app.dependency_overrides[get_settings] = lambda: Settings(ai_service_token=SecretStr(TOKEN))
    app.dependency_overrides[get_registry] = lambda: registry
    yield TestClient(app)
    app.dependency_overrides.clear()


@pytest.fixture
def client_without_store():
    app.dependency_overrides[get_settings] = lambda: Settings(ai_service_token=SecretStr(TOKEN))
    yield TestClient(app)                                       # lifespan 을 돌리지 않아 작업 저장소가 없다
    app.dependency_overrides.clear()


# ---------- 인증 · 저장소 ----------


def test_job_api_needs_internal_token(client_without_store):
    response = client_without_store.post("/jobs", json=body())

    assert response.status_code == 401
    assert response.json()["code"] == "INVALID_INTERNAL_TOKEN"


def test_job_api_without_store_is_unavailable(client_without_store):
    response = client_without_store.post("/jobs", json=body(), headers=AUTH)

    assert response.status_code == 503
    assert response.json()["code"] == "JOB_STORE_NOT_CONFIGURED"


# ---------- 접수 ----------


def test_new_job_is_accepted(client):
    response = client.post("/jobs", json=body(), headers=AUTH)

    assert response.status_code == 202
    job = response.json()
    assert job["jobId"] == 1 and job["jobType"] == "RECIPE_DRAFT" and job["status"] == "PENDING"
    assert "input" not in job and "leaseOwner" not in job      # 워커 내부 값은 돌려주지 않는다


def test_same_job_again_returns_existing_job(client):
    client.post("/jobs", json=body(), headers=AUTH)

    response = client.post("/jobs", json=body(), headers=AUTH)

    assert response.status_code == 200
    assert response.json()["status"] == "PENDING"


def test_same_job_id_with_other_content_is_conflict(client):
    client.post("/jobs", json=body(menuName="딸기라떼"), headers=AUTH)

    response = client.post("/jobs", json=body(menuName="바닐라라떼"), headers=AUTH)

    assert response.status_code == 409
    assert response.json()["code"] == "JOB_CONFLICT"


def test_unknown_input_fields_are_dropped(client, registry):
    client.post("/jobs", json=body(menuName="딸기라떼", memo="모르는 칸"), headers=AUTH)

    assert registry.get(1).input == {"menuName": "딸기라떼"}


def test_job_type_without_graph_is_rejected(client, monkeypatch):
    # 지금은 모든 작업 종류에 그래프가 있다. 접수 목록에서 하나를 빼서 거절 경로를 본다
    monkeypatch.delitem(JOB_INPUTS, JobType.PURCHASE_EXECUTE)

    response = client.post("/jobs", json=body(job_type="PURCHASE_EXECUTE"), headers=AUTH)

    assert response.status_code == 400
    assert response.json()["code"] == "UNSUPPORTED_JOB_TYPE"


def contract_json(folder: str, name: str) -> dict:
    return json.loads((Path(__file__).resolve().parents[2] / "contracts" / folder / name).read_text(encoding="utf-8"))


def test_purchase_execute_job_is_accepted_with_command_id(client, registry):
    job_input = contract_json("purchase-execute", "job.params.json")

    response = client.post("/jobs", json={"jobId": 1, "jobType": "PURCHASE_EXECUTE", "workflowKey": "CHECKOUT:1",
                                          "input": job_input}, headers=AUTH)

    assert response.status_code == 202
    assert registry.get(1).input == job_input


@pytest.mark.parametrize("job_input", [{}, {"commandId": "not-a-uuid"}], ids=["empty", "bad-id"])
def test_purchase_execute_job_without_command_id_is_rejected(client, job_input):
    response = client.post("/jobs", json={"jobId": 1, "jobType": "PURCHASE_EXECUTE", "workflowKey": "CHECKOUT:1",
                                          "input": job_input}, headers=AUTH)

    assert (response.status_code, response.json()["code"]) == (400, "INVALID_JOB_INPUT")


def purchase_job(job_input):
    return {"jobId": 1, "jobType": "PURCHASE_SUGGEST", "workflowKey": "purchase:store:1:item:21:0", "input": job_input}


def test_purchase_suggest_job_is_accepted_with_empty_input(client, registry):
    response = client.post("/jobs", json=purchase_job({}), headers=AUTH)

    assert response.status_code == 202
    assert registry.get(1).input == {}


def test_purchase_alternatives_job_is_accepted_with_suggestion_and_version(client, registry):
    # 단골 가게 "대안 탐색": 대안을 붙일 제안과 사장님이 본 버전
    response = client.post("/jobs", json=purchase_job({"suggestionId": 140, "baseVersion": 1}), headers=AUTH)

    assert response.status_code == 202
    assert registry.get(1).input == {"suggestionId": 140, "baseVersion": 1}


@pytest.mark.parametrize(
    "job_input",
    [
        {"suggestionId": 140},                                  # 한 칸만 오면 어느 작업인지 짐작하지 않는다
        {"baseVersion": 1},
        {"suggestionId": "140", "baseVersion": 1},              # 글자로 온 번호는 바꿔 읽지 않는다
        {"suggestionId": 140, "baseVersion": 0},
    ],
)
def test_purchase_job_with_wrong_alternatives_input_is_rejected(client, job_input):
    response = client.post("/jobs", json=purchase_job(job_input), headers=AUTH)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_JOB_INPUT"


SALES_ANALYSIS_INPUT = {"scope": "SALES", "from": "2026-11-01", "to": "2026-11-30", "compareFrom": None, "compareTo": None}


def test_sales_analysis_job_is_accepted(client, registry):
    response = client.post("/jobs", json=body(job_type="OPERATIONS_ANALYSIS", **SALES_ANALYSIS_INPUT), headers=AUTH)

    assert response.status_code == 202
    assert registry.get(1).input == {**SALES_ANALYSIS_INPUT, "stage": "COMBINED", "actionTypes": [], "diagnosisJobId": None}


HOME_ANALYSIS_INPUT = {"scope": "HOME", "businessDate": "2026-12-02"}


def test_home_analysis_job_is_accepted(client, registry):
    # 운영 분석은 scope 로 입력 모양이 갈린다: SALES 는 기간, HOME 은 기준 날짜
    response = client.post("/jobs", json=body(job_type="OPERATIONS_ANALYSIS", **HOME_ANALYSIS_INPUT), headers=AUTH)

    assert response.status_code == 202
    assert registry.get(1).input == HOME_ANALYSIS_INPUT


@pytest.mark.parametrize(
    "job_input",
    [
        {"scope": "HOME"},                                              # 기준 날짜 없음
        {**SALES_ANALYSIS_INPUT, "scope": "HOME"},                      # HOME 인데 매출 분석의 칸만 있음
        {**HOME_ANALYSIS_INPUT, "scope": "SALES"},                      # SALES 인데 기간 없음
        {**HOME_ANALYSIS_INPUT, "scope": "INVENTORY"},                  # 모르는 scope
        {"businessDate": "2026-12-02"},                                 # scope 없음
    ],
)
def test_operations_analysis_input_must_match_its_scope(client, job_input):
    response = client.post("/jobs", json=body(job_type="OPERATIONS_ANALYSIS", **job_input), headers=AUTH)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_JOB_INPUT"


def test_wrong_input_is_rejected_without_echoing_it(client):
    response = client.post("/jobs", json=body(menuName=""), headers=AUTH)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_JOB_INPUT"
    assert "errors" not in response.json()


@pytest.mark.parametrize(
    "bad",
    [
        {**body(), "jobId": 0},                                 # Spring ai_job_id 는 1부터
        {**body(), "jobType": "MAKE_COFFEE"},                   # 없는 작업 종류
        {**body(), "workflowKey": ""},
    ],
)
def test_malformed_request_is_400(client, bad):
    response = client.post("/jobs", json=bad, headers=AUTH)

    assert response.status_code == 400
    assert response.json()["code"] == "INVALID_REQUEST"


# ---------- 조회 · 취소 ----------


def test_get_job(client):
    client.post("/jobs", json=body(), headers=AUTH)

    assert client.get("/jobs/1", headers=AUTH).json()["status"] == "PENDING"
    assert client.get("/jobs/2", headers=AUTH).status_code == 404


def test_cancel_job(client):
    client.post("/jobs", json=body(), headers=AUTH)

    response = client.post("/jobs/1/cancel", headers=AUTH)

    assert response.status_code == 200
    assert response.json()["status"] == "CANCELED"
    assert client.post("/jobs/1/cancel", headers=AUTH).json()["status"] == "CANCELED"   # 다시 불러도 같다
    assert client.post("/jobs/2/cancel", headers=AUTH).json()["code"] == "JOB_NOT_FOUND"


@pytest.mark.parametrize("stage", ["DIAGNOSIS", "ACTIONS"])
def test_staged_sales_uses_versioned_intake_without_losing_stage(client, registry, stage):
    job_input = {**SALES_ANALYSIS_INPUT, "stage": stage}
    if stage == "ACTIONS":
        job_input.update(actionTypes=["MENU"], diagnosisJobId=42)
    job = body(job_type="OPERATIONS_ANALYSIS", **job_input)
    assert client.post("/jobs/sales-staged", json=job, headers=AUTH).status_code == 202
    assert client.post("/jobs/sales-staged", json=job, headers=AUTH).status_code == 200
    assert registry.get(1).input["stage"] == stage


def test_staged_sales_intake_does_not_accept_legacy_or_unrelated_jobs(client, registry):
    for job in [body(), body(job_type="OPERATIONS_ANALYSIS", **SALES_ANALYSIS_INPUT)]:
        assert client.post("/jobs/sales-staged", json=job, headers=AUTH).status_code == 400
    assert registry.get(1) is None
