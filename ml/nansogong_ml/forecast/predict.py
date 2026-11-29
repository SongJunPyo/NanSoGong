"""5단계 다음 7일 예측 → demand_forecast 표 모양 (DB 에 쓰지 않는다: 미리보기)

    python -m nansogong_ml.forecast.predict [모델버전]      (bash ml/run.sh predict)

- 저장된 모델(ml/data/models/<버전>/)을 불러와 '데이터 마지막 날 다음 날'부터 7일을 예측한다
- 휴무일(정기 휴무 · 임시휴무)은 모델을 거치지 않고 0
- drivers: 화면 근거 표시용 JSON (키는 camelCase)
    baseQty     예측의 출발점 base (최근 4주 같은 요일 평균)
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
from nansogong_ml.forecast.features import FEATURES, add_features, to_model_input
from nansogong_ml.forecast.train import predict_qty

DOW_KO = "월화수목금토일"
# 사장님에게 보여 줄 요인 (매장 · 메뉴 · 가격 · 과거 판매량은 '메뉴 크기'라서 요인으로 보여 주지 않는다)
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
    out = MODEL_DIR / version
    meta = json.loads((out / "meta.json").read_text())
    if meta["features"] != FEATURES:
        raise SystemExit(f"{version} 은 지금 코드와 피처가 다릅니다. bash ml/run.sh train 으로 다시 학습하세요")
    models = {name: lgb.Booster(model_file=str(out / f"{name}.txt")) for name in ("point", "lower", "upper")}
    return models, meta


def future_frame(daily: pd.DataFrame, raw: dict, meta: dict, days: int) -> pd.DataFrame:
    """메뉴마다 '그 매장 데이터 마지막 날 + 1' 부터 days 일. 판매 중지(INACTIVE) · 학습 때 없던 메뉴는 뺀다"""
    if days > HORIZON_DAYS:
        raise ValueError(f"과거 판매 피처가 {HORIZON_DAYS}일 전 값이라 {HORIZON_DAYS}일까지만 예측할 수 있다")
    menus = raw["menus"].set_index("menu_id")
    known = set(meta["categories"]["menu_id"])
    cutoff = daily.groupby("store_id")["date"].max()
    rows = [
        (s, m, cutoff[s] + pd.Timedelta(k, unit="D"))
        for (s, m) in daily[["store_id", "menu_id"]].drop_duplicates().itertuples(index=False, name=None)
        if m in known and menus.loc[m, "sale_status"] != "INACTIVE"
        for k in range(1, days + 1)
    ]
    future = pd.DataFrame(rows, columns=["store_id", "menu_id", "date"])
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


def forecast_next_days(version: str | None = None, days: int = HORIZON_DAYS) -> pd.DataFrame:
    """다음 days 일 예측. 반환 칸 = demand_forecast 표 (demand_forecast_id · created_at 은 DB 가 채운다)"""
    version = version or latest_version()
    models, meta = load_models(version)
    raw = load_raw()
    daily = build_daily(raw)
    future = future_frame(daily, raw, meta, days)
    feat = add_features(pd.concat([daily, future], ignore_index=True), raw["menus"], raw["schedules"])
    feat = feat[feat["qty"].isna()].reset_index(drop=True)  # 미래 줄만
    # 판매 기록이 7일이 안 돼 base 가 없는 메뉴는 예측하지 않는다 (휴무일 0 은 그대로 낸다)
    feat = feat[feat["base"].notna() | feat["closed_reason"].notna()].reset_index(drop=True)

    open_ = feat["closed_reason"].isna().to_numpy()
    point = np.zeros(len(feat))
    lower = np.zeros(len(feat))
    upper = np.zeros(len(feat))
    contrib = np.zeros((len(feat), len(FEATURES) + 1))
    if open_.any():
        point[open_], lower[open_], upper[open_] = predict_qty(models, feat[open_], meta["categories"])
        contrib[open_] = models["point"].predict(to_model_input(feat[open_], meta["categories"]), pred_contrib=True)

    days_ = schedule_days(raw["schedules"])
    days_ = days_[days_["schedule_type"].isin(DRIVER_SCHEDULE_TYPES)]
    sched = days_.groupby(["store_id", "date"])["schedule_id"].apply(lambda s: sorted(int(i) for i in s)).to_dict()
    data_until = f"{daily['date'].max():%Y-%m-%d}"

    return pd.DataFrame({
        "store_id": feat["store_id"].astype(int),
        "menu_id": feat["menu_id"].astype(int),
        "target_date": feat["date"].dt.date,
        "predicted_qty": np.round(point, 2),
        "lower_qty": np.round(lower, 2),
        "upper_qty": np.round(upper, 2),
        "model_version": version,
        "drivers": [
            json.dumps(drivers_for(r, contrib[i], sched.get((r["store_id"], r["date"]), []), data_until), ensure_ascii=False)
            for i, r in feat.iterrows()
        ],
    })


def main():
    version = sys.argv[1] if len(sys.argv) > 1 else None
    out = forecast_next_days(version)
    raw = load_raw()
    names = raw["menus"].set_index("menu_id")["name"]
    stores = raw["stores"].set_index("store_id")["name"]

    print("=== 5단계 다음 7일 예측 (미리보기 · DB 에 쓰지 않음) ===")
    print(f"model_version = {out['model_version'].iloc[0]} · {len(out)}줄 "
          f"({out['target_date'].min()} ~ {out['target_date'].max()}, 메뉴 {out['menu_id'].nunique()}개)")
    for s, g in out.groupby("store_id"):
        table = g.assign(메뉴=g["menu_id"].map(names), 날짜=pd.to_datetime(g["target_date"]).dt.strftime("%m-%d(%a)"))
        table = table.pivot(index="메뉴", columns="날짜", values="predicted_qty").round(0).astype(int)
        print(f"\n[{stores[s]}] 예측 판매량 (개)")
        print(table.to_string())

    print("\n[demand_forecast 모양 그대로 — 앞 5줄]")
    with pd.option_context("display.max_colwidth", 200, "display.width", 250):
        print(out.head(5).to_string(index=False))
    exam = out[out["drivers"].str.contains("시험|방학|행사|공휴일")]
    if len(exam):
        print("\n[일정 · 공휴일 요인이 붙은 예]")
        with pd.option_context("display.max_colwidth", 200, "display.width", 250):
            print(exam.head(3).to_string(index=False))


if __name__ == "__main__":
    main()
