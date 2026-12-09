"""LightGBM 예측 계산 (lgbm_core) — 실제 모델 파일(ai/models/lgbm-v2)로, DB · 외부 호출 없이.

학습 코드(ml/)와 같은 값을 내는지는 ml 미리보기 예측과 공용 DB 데이터로 따로 비교했다 (PR 본문).
여기서는 규칙을 본다: 모델 · 기준값 갈림, 휴무 0, 자료 부족, 순서, 예측 기간 상한.
"""

from datetime import date, timedelta
from pathlib import Path

import pytest

from app.forecast import lgbm_core as core

MODEL_DIR = Path(__file__).resolve().parents[1] / "models" / "lgbm-v2"
D = date(2026, 11, 23)                      # 분석 기간 마지막 날 (월요일)
HISTORY = [D - timedelta(days=27 - i) for i in range(28)]
TARGETS = [D + timedelta(days=k) for k in range(1, 15)]
KNOWN_STORE, KNOWN_MENU = 1, 7              # 학습에 있던 매장 · 메뉴 (meta.json categories)


@pytest.fixture(scope="module")
def model():
    return core.Model.load(MODEL_DIR, "lgbm-v2")


def weekly_sales(weekday_qty=30, weekend_qty=12, received=28):
    """요일 패턴이 있는 판매. 앞쪽 (28 − received)일은 미수신(None)"""
    return {d: (None if i < 28 - received else (weekend_qty if d.weekday() >= 5 else weekday_qty)) for i, d in enumerate(HISTORY)}


def store(store_id=KNOWN_STORE, **kw):
    return core.StoreInput(store_id, HISTORY[0], D, kw.pop("targets", TARGETS), **kw)


def test_model_loads_two_horizons_with_same_features(model):
    assert set(model.boosters) == {7, 14}
    assert model.trained_until == "2026-12-09"
    assert "store_id" in model.features and "recent_ratio" in model.features


def test_known_store_and_menu_use_the_model(model):
    [result] = core.predict(model, store(), [core.MenuInput(KNOWN_MENU, "커피", weekly_sales())])

    assert [p.target_date for p in result.points] == TARGETS
    for p in result.points:
        assert p.drivers["method"] == "MODEL"
        assert p.drivers["trainedUntil"] == "2026-12-09" and p.drivers["dataUntil"] == "2026-11-23"
        assert 0 <= p.lower <= p.predicted <= p.upper
    # 요일 패턴을 따라간다: 평일 예측이 주말 예측보다 크다
    weekday = [p.predicted for p in result.points if p.target_date.weekday() < 5]
    weekend = [p.predicted for p in result.points if p.target_date.weekday() >= 5]
    assert min(weekday) > max(weekend)


def test_unknown_store_uses_same_weekday_average_not_the_model(model):
    sales = weekly_sales()
    sales[D - timedelta(days=6)] = 40           # 지난주 화요일만 40 → 화요일 평균은 (40 + 30 + 30 + 30) / 4 = 32.5
    [result] = core.predict(model, store(store_id=999), [core.MenuInput(KNOWN_MENU, "커피", sales)])

    tuesday = next(p for p in result.points if p.target_date.weekday() == 1 and (p.target_date - D).days <= 7)
    assert tuesday.drivers == {"method": "BASELINE", "reason": "NOT_IN_MODEL", "baseQty": 32.5, "scheduleIds": [], "dataUntil": "2026-11-23"}
    assert (tuesday.predicted, tuesday.lower, tuesday.upper) == (32.5, 30.0, 40.0)


def test_closed_day_of_known_menu_keeps_model_method(model):
    [result] = core.predict(model, store(closed={TARGETS[0]}), [core.MenuInput(KNOWN_MENU, "커피", weekly_sales())])

    assert result.points[0].predicted == 0.0
    assert result.points[0].drivers == {"method": "MODEL", "closed": True, "scheduleIds": [], "dataUntil": "2026-11-23",
                                        "trainedUntil": "2026-12-09"}
    assert result.points[1].drivers["method"] == "MODEL" and "closed" not in result.points[1].drivers


def test_meta_without_data_until_fails_as_load_error(model, tmp_path):
    import json
    import shutil
    shutil.copytree(MODEL_DIR, tmp_path / "m")
    meta = json.loads((tmp_path / "m" / "meta.json").read_text(encoding="utf-8"))
    del meta["dataUntil"]
    (tmp_path / "m" / "meta.json").write_text(json.dumps(meta), encoding="utf-8")
    with pytest.raises(core.ModelLoadError):
        core.Model.load(tmp_path / "m", "lgbm-v2")


def test_unknown_menu_in_known_store_uses_baseline(model):
    [result] = core.predict(model, store(), [core.MenuInput(999, "커피", weekly_sales())])

    assert {p.drivers["method"] for p in result.points} == {"BASELINE"}


def test_closed_days_are_zero_and_excluded_from_history(model):
    closed_target = TARGETS[2]
    closed_history = D - timedelta(days=7)
    sales = weekly_sales()
    sales[closed_history] = 0                   # 휴무일 0 은 '안 팔림'이 아니다 → 평균에서 빠져야 한다
    closed = {closed_target, closed_history}

    [result] = core.predict(model, store(store_id=999, closed=closed), [core.MenuInput(KNOWN_MENU, "커피", sales)])

    by_day = {p.target_date: p for p in result.points}
    assert by_day[closed_target].predicted == 0.0
    # 휴무일에도 그 메뉴의 방식을 넣는다 (#201 계약: 모든 줄에 method)
    assert by_day[closed_target].drivers == {"method": "BASELINE", "reason": "NOT_IN_MODEL", "closed": True,
                                             "scheduleIds": [], "dataUntil": "2026-11-23"}
    same_weekday = D + timedelta(days=7)        # closed_history 와 같은 요일: 휴무일을 빼고 평균 → 30
    assert by_day[same_weekday].predicted == 30.0


def test_too_few_received_days_is_not_forecast(model):
    results = core.predict(model, store(), [
        core.MenuInput(KNOWN_MENU, "커피", weekly_sales(received=13)),
        core.MenuInput(8, "커피", weekly_sales(received=14)),
    ])

    assert results[0].points is None            # 0 으로 채우지 않고 예측하지 않음
    assert results[1].points is not None
    assert [r.menu_id for r in results] == [KNOWN_MENU, 8]   # 요청과 같은 순서


def test_schedule_ids_and_flags(model):
    exam = core.Schedule(41, "EXAM", TARGETS[0], TARGETS[4])
    unknown_other = core.Schedule(42, "OTHER", TARGETS[0], TARGETS[0], "UNKNOWN")   # 예상 영향을 모르면 피처 0, 근거 ID 에는 남긴다

    [result] = core.predict(model, store(schedules=[exam, unknown_other]), [core.MenuInput(KNOWN_MENU, "커피", weekly_sales())])

    assert result.points[0].drivers["scheduleIds"] == [41, 42]
    assert result.points[5].drivers["scheduleIds"] == []


def test_targets_beyond_14_days_are_rejected(model):
    with pytest.raises(ValueError):
        core.predict(model, store(targets=[D + timedelta(days=15)]), [core.MenuInput(KNOWN_MENU, "커피", weekly_sales())])


def test_missing_model_files_fail_to_load(tmp_path):
    with pytest.raises(core.ModelLoadError):
        core.Model.load(tmp_path, "lgbm-v2")
