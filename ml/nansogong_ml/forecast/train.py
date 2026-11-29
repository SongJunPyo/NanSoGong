"""3 · 4단계 LightGBM 학습 + 구간 예측

    python -m nansogong_ml.forecast.train      (bash ml/run.sh train)

- 시간 순서로 나눈다: [학습] ... | [검증 30일] | [테스트 마지막 90일]
  검증 = 조기 종료용 (검증 오차가 더 줄지 않으면 나무 추가를 멈춘다) · 테스트 = 성능 확인용 (학습에 전혀 안 씀)
- 예측값(predicted_qty): objective="poisson" — 판매 '개수'(0 이상 정수)에 맞는 학습 방식. 전 메뉴를 모델 하나로
  출발점을 log(base) 로 주고(init_score) 모델은 "base 의 몇 배인지"만 배운다 → 예측 = base × 모델이 배운 배수
- 구간(lower_qty · upper_qty): objective="quantile" alpha 0.1 · 0.9 — "실제 판매가 이 값보다 작을 확률 10% · 90%"
  → 두 값 사이에 실제값이 들어올 확률 ≈ 80%. 이 둘도 '판매 ÷ base' 비율을 배우고 base 를 곱해 개수로 바꾼다
- base · 비율을 쓰는 이유는 features.py 맨 위 설명
- 성능 확인 뒤, 같은 나무 수로 '전체 기간'을 다시 학습해 저장한다 (가장 최근 판매까지 배운 모델로 예측)
  → ml/data/models/<model_version>/ (point · lower · upper .txt + meta.json)
"""
import json

import lightgbm as lgb
import numpy as np
import pandas as pd

from nansogong_ml.forecast.config import MODEL_DIR, MODEL_NAME, TEST_DAYS, VAL_DAYS
from nansogong_ml.forecast.data import build_daily, load_raw
from nansogong_ml.forecast.features import CAT_FEATURES, FEATURES, add_features, category_values, to_model_input

BASE_PARAMS = {
    "learning_rate": 0.05,
    "num_leaves": 31,
    "min_data_in_leaf": 50,
    "feature_fraction": 0.9,
    "bagging_fraction": 0.8,
    "bagging_freq": 1,
    "seed": 42,
    "verbose": -1,
}
MODELS = {  # 이름: 학습 방식
    "point": {"objective": "poisson", "metric": "poisson"},
    "lower": {"objective": "quantile", "alpha": 0.1, "metric": "quantile"},
    "upper": {"objective": "quantile", "alpha": 0.9, "metric": "quantile"},
}
MAX_ROUNDS = 5000
EARLY_STOP = 200


def training_frame() -> tuple[pd.DataFrame, dict]:
    raw = load_raw()
    df = add_features(build_daily(raw), raw["menus"], raw["schedules"])
    # 휴무일은 학습에서 뺀다. base 가 없는 메뉴 첫 7일도 뺀다 (비교할 과거 판매가 없다)
    df = df[df["closed_reason"].isna() & df["base"].notna()].reset_index(drop=True)
    return df, raw


def split(df: pd.DataFrame) -> dict[str, pd.DataFrame]:
    last = pd.Timestamp(df["date"].max())
    test_start = last - pd.Timedelta(TEST_DAYS - 1, unit="D")
    val_start = test_start - pd.Timedelta(VAL_DAYS, unit="D")
    return {
        "train": df[df["date"] < val_start],
        "val": df[(df["date"] >= val_start) & (df["date"] < test_start)],
        "test": df[df["date"] >= test_start],
    }


def dataset(name: str, part: pd.DataFrame, cats: dict, reference=None) -> lgb.Dataset:
    """point: 정답 = 개수, 출발점 = log(base) / lower · upper: 정답 = 개수 ÷ base"""
    x = to_model_input(part, cats)
    if name == "point":
        return lgb.Dataset(x, part["qty"], init_score=np.log(part["base"]),
                           categorical_feature=CAT_FEATURES, reference=reference)
    return lgb.Dataset(x, part["qty"] / part["base"], categorical_feature=CAT_FEATURES, reference=reference)


def fit(name: str, train: pd.DataFrame, cats: dict, val: pd.DataFrame | None = None, rounds: int | None = None):
    params = {**BASE_PARAMS, **MODELS[name]}
    dtrain = dataset(name, train, cats)
    if val is None:
        return lgb.train(params, dtrain, num_boost_round=rounds)
    return lgb.train(
        params, dtrain, num_boost_round=MAX_ROUNDS, valid_sets=[dataset(name, val, cats, dtrain)],
        callbacks=[lgb.early_stopping(EARLY_STOP, verbose=False)],
    )


def interval(lower: np.ndarray, upper: np.ndarray, point: np.ndarray) -> tuple[np.ndarray, np.ndarray]:
    """하한 ≤ 예측 ≤ 상한, 0 이상으로 정리 (두 모델을 따로 학습해 가끔 순서가 뒤바뀐다)"""
    lo = np.clip(np.minimum.reduce([lower, upper, point]), 0, None)
    hi = np.maximum.reduce([lower, upper, point])
    return lo, hi


def predict_qty(models: dict, part: pd.DataFrame, cats: dict) -> tuple[np.ndarray, np.ndarray, np.ndarray]:
    """(예측, 하한, 상한) 개수. 조기 종료한 모델은 고른 나무 수까지만 쓴다 (LightGBM 기본 동작)"""
    x = to_model_input(part, cats)
    base = part["base"].to_numpy()
    point = np.exp(models["point"].predict(x, raw_score=True) + np.log(base))
    lo, hi = interval(models["lower"].predict(x) * base, models["upper"].predict(x) * base, point)
    return point, lo, hi


def main():
    df, raw = training_frame()
    parts = split(df)
    cats = category_values(df)
    menus = raw["menus"].set_index("menu_id")
    stores = raw["stores"].set_index("store_id")

    print("=== 3단계 LightGBM 학습 ===")
    for k, p in parts.items():
        print(f"{k:5s}: {p['date'].min():%Y-%m-%d} ~ {p['date'].max():%Y-%m-%d} ({p['date'].nunique()}일, {len(p):,}줄)")

    models = {name: fit(name, parts["train"], cats, parts["val"]) for name in MODELS}
    test = parts["test"].copy()
    test["pred"], test["lower"], test["upper"] = predict_qty(models, test, cats)
    test["abs_err"] = (test["pred"] - test["qty"]).abs()

    mae = test["abs_err"].mean()
    bias = test["qty"].sum() / test["pred"].sum()
    sold = test[test["qty"] > 0]  # 실제 0개인 날은 % 를 못 구해서 뺀다
    mape = (sold["abs_err"] / sold["qty"]).mean()
    wmape = test["abs_err"].sum() / test["qty"].sum()  # 오차 합 ÷ 판매 합 (많이 팔리는 메뉴를 더 크게 반영)
    print(f"\n조기 종료로 고른 나무 수: { {n: m.best_iteration for n, m in models.items()} }")
    print(f"\n✅ 테스트 MAE (평균 절대 오차) = {mae:.2f}개  — 하루 메뉴 하나당 평균 {mae:.1f}개 틀림 "
          f"(하루 평균 판매 {test['qty'].mean():.1f}개)")
    print(f"✅ WMAPE (오차 합 ÷ 판매 합, 많이 팔리는 메뉴를 더 크게 반영) = {wmape:.1%}")
    print(f"✅ MAPE (하루 메뉴 하나당 몇 % 틀렸는지의 평균) = {mape:.1%}  — 실제 0개인 날 {len(test) - len(sold)}줄 제외")
    print(f"✅ 치우침 (실제 합 ÷ 예측 합) = {bias:.3f}  — 1 이면 덜 · 더 예측하는 쪽으로 쏠리지 않음")
    by_q = test.groupby(test["date"].dt.to_period("M")).apply(lambda g: g["qty"].sum() / g["pred"].sum())
    print("   월별: " + " · ".join(f"{p.month}월 {v:.3f}" for p, v in by_q.items()))

    top = test.groupby(["store_id", "menu_id"]).agg(MAE=("abs_err", "mean"), 실제평균=("qty", "mean"))
    top["WMAPE"] = (top["MAE"] / top["실제평균"]).map("{:.0%}".format)
    top = top.sort_values("MAE", ascending=False).head(10)
    top.insert(0, "매장", [stores.loc[s, "name"] for s, _ in top.index])
    top.insert(1, "메뉴", [menus.loc[m, "name"] for _, m in top.index])
    print("\n[매장 · 메뉴별 MAE 상위 10개] 많이 팔리는 메뉴일수록 개수 오차가 크다 → WMAPE 도 함께 본다")
    print(top.round(2).to_string())

    imp = pd.Series(models["point"].feature_importance("gain"), index=FEATURES)
    imp = (imp / imp.sum()).sort_values(ascending=False)
    print("\n[피처 중요도] gain = 그 피처로 나눴을 때 오차가 줄어든 양의 비율")
    print(imp.map("{:.1%}".format).to_string())

    print("\n=== 4단계 구간 예측 (하한 10% · 상한 90%) ===")
    inside = (test["qty"] >= test["lower"]) & (test["qty"] <= test["upper"])
    print(f"✅ 테스트 기간 실제값이 구간 안에 들어온 비율: {inside.mean():.1%} (목표 80% 근처)")
    print(f"   실제 < 하한: {(test['qty'] < test['lower']).mean():.1%} · 실제 > 상한: {(test['qty'] > test['upper']).mean():.1%}"
          f" · 평균 구간 폭: {(test['upper'] - test['lower']).mean():.1f}개")
    by_store = inside.groupby(test["store_id"]).mean().rename(index=stores["name"])
    print("   매장별: " + " · ".join(f"{s} {v:.0%}" for s, v in by_store.items()))

    # 저장: 같은 나무 수로 전체 기간을 다시 학습
    cutoff = pd.Timestamp(df["date"].max())
    version = f"{MODEL_NAME}-{cutoff:%Y%m%d}"
    out = MODEL_DIR / version
    out.mkdir(parents=True, exist_ok=True)
    for name, m in models.items():
        fit(name, df, cats, rounds=m.best_iteration).save_model(str(out / f"{name}.txt"))
    meta = {
        "modelVersion": version,
        "dataUntil": f"{cutoff:%Y-%m-%d}",
        "features": FEATURES,
        "categories": {k: [int(v) if isinstance(v, (int, np.integer)) else v for v in vs] for k, vs in cats.items()},
        "rounds": {n: m.best_iteration for n, m in models.items()},
        "test": {
            "from": f"{parts['test']['date'].min():%Y-%m-%d}", "to": f"{cutoff:%Y-%m-%d}",
            "mae": round(float(mae), 3), "mape": round(float(mape), 3), "wmape": round(float(wmape), 3), "actualOverPredicted": round(float(bias), 3),
            "intervalCoverage": round(float(inside.mean()), 3),
        },
    }
    (out / "meta.json").write_text(json.dumps(meta, ensure_ascii=False, indent=2))
    print(f"\n💾 전체 기간으로 다시 학습해 저장: ml/data/models/{version}/ (model_version = {version})")


if __name__ == "__main__":
    main()
