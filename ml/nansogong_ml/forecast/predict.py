"""5단계 다음 14일 예측 → demand_forecast 표 모양 (DB 에 쓰지 않는다: 미리보기)

    python -m nansogong_ml.forecast.predict [모델버전]      (bash ml/run.sh predict)

- 저장된 모델(ml/data/models/<버전>/)을 불러와 '데이터 마지막 날 다음 날'부터 14일을 예측한다
  1~7일 앞은 gap7 모델, 8~14일 앞은 gap14 모델 (features.py 맨 위 설명)
- 휴무일(정기 휴무 · 임시휴무)은 모델을 거치지 않고 0
- drivers: 화면 근거 표시용 JSON (키는 camelCase)
    baseQty     예측의 출발점 base (같은 요일 평균)
    factors     달력 · 일정 요인이 base 에서 몇 % 올리고 내렸는지 (LightGBM 기여도, 근사치) 큰 순 3개
    scheduleIds 그날 걸린 일정 ID (시험 · 방학 · 지역행사 · 기타 · 임시휴무)
    dataUntil   예측에 쓴 판매 데이터 마지막 날
"""
import json
import sys

import lightgbm as lgb
import numpy as np
import pandas as pd

from nansogong_ml.forecast.config import HORIZON_DAYS, MODEL_DIR
from nansogong_ml.forecast.data import build_daily, closed_reason, load_raw, schedule_days
from nansogong_ml.forecast.features import FEATURES, HORIZONS, add_features, to_model_input
from nansogong_ml.forecast.train import predict_qty

DOW_KO = "월화수목금토일"
# 사장님에게 보여 줄 요인 (매장 · 메뉴 · 과거 판매량은 '메뉴 크기'라서 요인으로 보여 주지 않는다)
FACTOR_LABELS = {
    "dow": lambda v: f"{DOW_KO[int(v)]}요일",
    "is_weekend": lambda v: "주말" if v else "평일",
    "month": lambda v: f"{int(v)}월",
    "is_holiday": lambda v: "공휴일" if v else None,
    "is_exam": lambda v: "시험 기간" if v else None,
    "is_vacation": lambda v: "방학" if v else None,
    "is_local_event": lambda v: "지역 행사" if v else None,
    "is_other_increase": lambda v: "기타 일정(증가 예상)" if v else None,
    "is_other_decrease": lambda v: "기타 일정(감소 예상)" if v else None,
}
DRIVER_SCHEDULE_TYPES = {"EXAM", "VACATION", "LOCAL_EVENT", "OTHER", "TEMP_CLOSURE"}


def latest_version() -> str:
    versions = sorted(p.parent.name for p in MODEL_DIR.glob("*/meta.json"))  # 이름 끝이 날짜라 마지막 = 최신
    if not versions:
        raise SystemExit("저장된 모델이 없습니다. 먼저 bash ml/run.sh train")
    return versions[-1]


def load_models(version: str):
    """→ ({gap: {point · lower · upper}}, meta)"""
    out = MODEL_DIR / version
    meta = json.loads((out / "meta.json").read_text())
    if meta.get("features") != FEATURES or "horizons" not in meta:
        raise SystemExit(f"{version} 은 지금 코드와 모양이 다릅니다. bash ml/run.sh train 으로 다시 학습하세요")
    models = {
        int(gap): {name: lgb.Booster(model_file=str(out / f"gap{gap}" / f"{name}.txt")) for name in ("point", "lower", "upper")}
        for gap in meta["horizons"]
    }
    return models, meta


def gap_for(days_ahead: int) -> int:
    """며칠 앞(1부터)을 예측하나 → 쓸 모델의 gap (그 날 수보다 크거나 같은 것 중 가장 작은 gap)"""
    return min(g for g in HORIZONS if g >= days_ahead)


def future_frame(daily: pd.DataFrame, raw: dict, known_menus: set, days: int) -> pd.DataFrame:
    """메뉴마다 '그 매장 데이터 마지막 날 + 1' 부터 days 일. 판매 중지(INACTIVE) · 학습 때 없던 메뉴는 뺀다"""
    if days > HORIZON_DAYS:
        raise ValueError(f"과거 판매 피처가 최대 {HORIZON_DAYS}일 전 값이라 {HORIZON_DAYS}일까지만 예측할 수 있다")
    menus = raw["menus"].set_index("menu_id")
    cutoff = daily.groupby("store_id")["date"].max()
    rows = [
        (s, m, cutoff[s] + pd.Timedelta(k, unit="D"), k)
        for (s, m) in daily[["store_id", "menu_id"]].drop_duplicates().itertuples(index=False, name=None)
        if m in known_menus and menus.loc[m, "sale_status"] != "INACTIVE"
        for k in range(1, days + 1)
    ]
    future = pd.DataFrame(rows, columns=["store_id", "menu_id", "date", "days_ahead"])
    future["qty"] = np.nan
    future["closed_reason"] = closed_reason(future, raw["stores"], schedule_days(raw["schedules"]))
    return future


def drivers_for(row: pd.Series, contrib: np.ndarray | None, sched_ids: list[int], data_until: str) -> dict:
    if row["closed_reason"]:
        return {"closed": row["closed_reason"], "scheduleIds": sched_ids, "dataUntil": data_until}
    factors = []
    for col, label_of in FACTOR_LABELS.items():
        label = label_of(row[col])
        effect = float(np.expm1(contrib[FEATURES.index(col)]))  # log 기여도 → 몇 % 올리고 내렸나
        if label and abs(effect) >= 0.03:
            factors.append((label, round(effect, 2)))
    factors.sort(key=lambda f: -abs(f[1]))
    return {
        "baseQty": round(float(row["base"]), 1),
        "factors": dict(factors[:3]),
        "scheduleIds": sched_ids,
        "dataUntil": data_until,
    }


def forecast_next_days(version: str | None = None, days: int = HORIZON_DAYS, raw: dict | None = None) -> pd.DataFrame:
    """다음 days 일 예측. 반환 칸 = demand_forecast 표 (demand_forecast_id · created_at 은 DB 가 채운다)"""
    version = version or latest_version()
    models, meta = load_models(version)
    raw = raw or load_raw()
    daily = build_daily(raw)
    known = set(meta["horizons"]["7"]["categories"]["menu_id"])
    future = future_frame(daily, raw, known, days)
    history = pd.concat([daily, future.drop(columns="days_ahead")], ignore_index=True)

    parts = []
    for gap, m in models.items():
        cats = meta["horizons"][str(gap)]["categories"]
        feat = add_features(history, raw["menus"], raw["schedules"], gap)
        feat = feat[feat["qty"].isna()].merge(future[["store_id", "menu_id", "date", "days_ahead"]],
                                               on=["store_id", "menu_id", "date"])
        feat = feat[feat["days_ahead"].map(gap_for) == gap]
        # 판매 기록이 짧아 base 가 없는 메뉴는 예측하지 않는다 (휴무일 0 은 그대로 낸다)
        feat = feat[feat["base"].notna() | feat["closed_reason"].notna()].reset_index(drop=True)
        open_ = feat["closed_reason"].isna().to_numpy()
        point, lower, upper = (np.zeros(len(feat)) for _ in range(3))
        contrib = np.zeros((len(feat), len(FEATURES) + 1))
        if open_.any():
            point[open_], lower[open_], upper[open_] = predict_qty(m, feat[open_], cats)
            contrib[open_] = m["point"].predict(to_model_input(feat[open_], cats), pred_contrib=True)
        feat["pred"], feat["lower"], feat["upper"] = point, lower, upper
        feat["contrib"] = list(contrib)
        parts.append(feat)
    feat = pd.concat(parts, ignore_index=True).sort_values(["store_id", "menu_id", "date"], ignore_index=True)

    days_ = schedule_days(raw["schedules"])
    days_ = days_[days_["schedule_type"].isin(DRIVER_SCHEDULE_TYPES)]
    sched = days_.groupby(["store_id", "date"])["schedule_id"].apply(lambda s: sorted(int(i) for i in s)).to_dict()
    data_until = f"{daily['date'].max():%Y-%m-%d}"

    return pd.DataFrame({
        "store_id": feat["store_id"].astype(int),
        "menu_id": feat["menu_id"].astype(int),
        "target_date": feat["date"].dt.date,
        "predicted_qty": np.round(feat["pred"], 2),
        "lower_qty": np.round(feat["lower"], 2),
        "upper_qty": np.round(feat["upper"], 2),
        "model_version": version,
        "drivers": [
            json.dumps(drivers_for(r, r["contrib"], sched.get((r["store_id"], r["date"]), []), data_until), ensure_ascii=False)
            for _, r in feat.iterrows()
        ],
    })


def main():
    version = sys.argv[1] if len(sys.argv) > 1 else None
    raw = load_raw()
    out = forecast_next_days(version, raw=raw)
    names = raw["menus"].set_index("menu_id")["name"]
    stores = raw["stores"].set_index("store_id")["name"]

    print(f"=== 5단계 다음 {HORIZON_DAYS}일 예측 (미리보기 · DB 에 쓰지 않음) ===")
    print(f"model_version = {out['model_version'].iloc[0]} · {len(out)}줄 "
          f"({out['target_date'].min()} ~ {out['target_date'].max()}, 메뉴 {out['menu_id'].nunique()}개)")
    for s, g in out.groupby("store_id"):
        table = g.assign(메뉴=g["menu_id"].map(names), 날짜=pd.to_datetime(g["target_date"]).dt.strftime("%m-%d"))
        table = table.pivot(index="메뉴", columns="날짜", values="predicted_qty").round(0).astype(int)
        print(f"\n[{stores[s]}] 예측 판매량 (개) — 앞 7일은 1~7일 모델, 뒤 7일은 8~14일 모델")
        print(table.to_string())

    print("\n[demand_forecast 모양 그대로 — 앞 3줄]")
    with pd.option_context("display.max_colwidth", 200, "display.width", 250):
        print(out.head(3).to_string(index=False))
    special = out[out["drivers"].str.contains("시험|방학|행사|공휴일|기타 일정")]
    if len(special):
        print("\n[일정 · 공휴일 요인이 붙은 예]")
        with pd.option_context("display.max_colwidth", 200, "display.width", 250):
            print(special.head(3).to_string(index=False))


if __name__ == "__main__":
    main()
