"""실행기 실행 명령: 환경변수 · 시작 정리 · 앱 조립 · 임시 결과 (#462). 서버 · 브라우저는 띄우지 않는다."""

import asyncio
import json
import logging
from pathlib import Path

import httpx
import pytest

pytest.importorskip("playwright")

from fastapi.testclient import TestClient  # noqa: E402

from app.models.executor import COMMAND_ADAPTER  # noqa: E402
from executor import serve  # noqa: E402
from executor.running import Ending  # noqa: E402
from executor.session import PROFILE_PREFIX  # noqa: E402

ENV = {"SPRING_BASE_URL": "http://spring:8080", "SAEBYEOK_MALL_BASE_URL": "https://saebyeok.example.com"}
COMMAND = COMMAND_ADAPTER.validate_python(json.loads(
    (Path(__file__).resolve().parents[2] / "contracts" / "executor" / "command.create-checkout.json").read_text(encoding="utf-8")))


SPRING = "SPRING_BASE_URL (http(s)://…)"
MALLS = "SAEBYEOK_MALL_BASE_URL · HANBAGUNI_MALL_BASE_URL 중 하나"
PORT = "EXECUTOR_PORT (1 ~ 65535)"


@pytest.mark.parametrize("env, missing", [
    ({}, [SPRING, MALLS]),
    ({"SPRING_BASE_URL": "http://spring:8080"}, [MALLS]),
    (ENV | {"SPRING_BASE_URL": "app:8080"}, [SPRING]),             # 주소 형식이 틀리면 첫 명령에서야 드러난다
    (ENV | {"EXECUTOR_PORT": "ten"}, [PORT]),
    (ENV | {"EXECUTOR_PORT": "0"}, [PORT]),
    (ENV | {"EXECUTOR_PORT": "70000"}, [PORT]),
    (ENV, []),
], ids=["nothing", "no-mall", "no-scheme", "port-text", "port-zero", "port-too-big", "enough"])
def test_missing_settings(env, missing):
    assert serve.missing_settings(env) == missing


def test_settings_keep_only_configured_malls_and_defaults():
    settings = serve.load_settings(ENV)

    assert settings.mall_urls == {"saebyeok": "https://saebyeok.example.com"}
    assert settings.port == 10000
    assert settings.work_dir.is_dir()                               # 기본은 시스템 임시 폴더


def test_settings_read_port_and_work_dir(tmp_path):
    settings = serve.load_settings(ENV | {"HANBAGUNI_MALL_BASE_URL": "https://hanbaguni.example.com",
                                          "EXECUTOR_PORT": "10001", "EXECUTOR_WORK_DIR": str(tmp_path)})

    assert set(settings.mall_urls) == {"saebyeok", "hanbaguni"}
    assert (settings.port, settings.work_dir) == (10001, tmp_path)


def test_built_app_answers_health_and_receives_commands(tmp_path):
    app = serve.build_app(serve.load_settings(ENV | {"EXECUTOR_WORK_DIR": str(tmp_path)}))

    async def scenario():
        transport = httpx.ASGITransport(app=app)
        async with httpx.AsyncClient(transport=transport, base_url="http://executor") as client:
            health = await client.get("/health")
            command = await client.post("/commands", content=b"{}", headers={"X-Command-Token": "t"})
            return health, command

    health, command = asyncio.run(scenario())
    assert (health.status_code, health.json()) == (200, {"status": "UP"})
    assert (command.status_code, command.json()["code"]) == (400, "INVALID_COMMAND")   # 명령 받기가 붙어 있다


def test_shutdown_waits_for_running_commands_and_closes_spring_client(monkeypatch, tmp_path):
    events = []

    class Receiver(serve.CommandReceiver):
        async def drain(self):
            events.append("drain")

    class Spring(httpx.AsyncClient):
        async def aclose(self):
            events.append("close")
            await super().aclose()

    monkeypatch.setattr(serve, "CommandReceiver", Receiver)
    monkeypatch.setattr(serve.httpx, "AsyncClient", Spring)
    app = serve.build_app(serve.load_settings(ENV | {"EXECUTOR_WORK_DIR": str(tmp_path)}))

    with TestClient(app) as client:                                 # 시작 · 종료(lifespan)를 돈다
        assert client.get("/health").status_code == 200
        assert events == []

    assert events == ["drain", "close"]


def test_result_reader_reports_lookup_error_when_command_ended_unexpectedly():
    result = asyncio.run(serve.read_result_unexpected(COMMAND, None, Ending.CHECKOUT_CREATED))

    assert (result.command_id, result.type, result.store_id) == (COMMAND.command_id, COMMAND.type, COMMAND.store_id)
    assert (result.status, result.error_code, result.data) == ("FAILED", "LOOKUP_ERROR", None)


def test_main_stops_with_names_when_settings_are_missing(monkeypatch, caplog):
    monkeypatch.setattr(serve.os, "environ", {"INTERNAL_API_TOKEN": "s3cret"})
    monkeypatch.setattr(serve, "configure_logging", lambda: None)

    with caplog.at_level(logging.ERROR), pytest.raises(SystemExit) as stopped:
        serve.main()

    assert stopped.value.code == 1
    assert "SPRING_BASE_URL" in caplog.text and "s3cret" not in caplog.text


def test_main_cleans_stale_browser_folders_and_serves_on_port(monkeypatch, tmp_path):
    stale = tmp_path / f"{PROFILE_PREFIX}old"
    stale.mkdir()
    served = {}
    monkeypatch.setattr(serve.os, "environ", ENV | {"EXECUTOR_WORK_DIR": str(tmp_path), "EXECUTOR_PORT": "10002"})
    monkeypatch.setattr(serve, "configure_logging", lambda: None)
    monkeypatch.setattr(serve.uvicorn, "run", lambda app, **options: served.update(options, app=app))

    serve.main()

    assert not stale.exists()                                      # 비정상 종료로 남은 브라우저 폴더를 지웠다
    assert (served["host"], served["port"], served["log_config"]) == ("0.0.0.0", 10002, None)
