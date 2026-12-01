"""2단계 피처(모델에 넣는 입력 값) 만들기

    python -m nansogong_ml.forecast.features      (bash ml/run.sh features)

🚨 과거 판매 피처는 모두 '예측하는 날보다 gap 일 이상 앞선' 판매만 쓴다 (gap = 7 또는 14)
   → 오늘 데이터까지 보고 다음 gap 일을 한 번에 예측할 때, 학습 때와 똑같은 방식으로 값을 만들 수 있다
   → 당일 · 미래 판매가 섞이지 않는다 (check_no_leak 이 실제로 확인한다)
   모델은 두 개다 (HORIZONS):
     1~7일 앞  모델: gap 7  — lag = 7일 전,  recent_mean = 7~13일 전 평균,  same_dow_mean = 7·14·21·28일 전 평균
     8~14일 앞 모델: gap 14 — lag = 14일 전, recent_mean = 14~20일 전 평균, same_dow_mean = 14·21·28·35일 전 평균
     8~14일 앞을 1~7일 예측값을 다시 넣어 이어서 예측하면 오차가 쌓여서, 따로 학습한다

📐 모델은 판매 '개수'가 아니라 '기준값(base)의 몇 배인지'를 배운다
   base = 같은 요일 평균 (없으면 recent_mean → lag)
   개수(lag · 평균 · 가격)를 그대로 넣으면 모델이 메뉴별 '예전 평균 수준'을 외워서,
   판매가 늘어나는 매장에서 예측이 계속 낮게 나왔다 (테스트 기간 실제/예측 1.08)
   → 과거 판매는 base 대비 비율(lag_ratio · recent_ratio)로만 넣는다
"""
import holidays
import numpy as np
import pandas as pd

from nansogong_ml.forecast.data import build_daily, load_raw, schedule_days

HORIZONS = {7: "1~7일 앞", 14: "8~14일 앞"}  # gap(과거 판매를 며칠 전부터 쓰나) → 이름
CAT_FEATURES = ["store_id", "menu_id", "category"]  # 숫자 크기에 뜻이 없는 값 → LightGBM category 타입
FEATURES = [
    "store_id", "menu_id", "category",
    "dow", "is_weekend", "month", "is_holiday",
    "lag_ratio", "recent_ratio",
    "is_exam", "is_vacation", "is_local_event",
    "is_other_increase", "is_other_decrease",
]
HISTORY_COLS = ["lag", "recent_mean", "same_dow_mean", "base", "lag_ratio", "recent_ratio"]
MIN_BASE = 0.5  # base 가 0 이면 비율 · log 를 못 구한다 → 최소 0.5개로 본다
# (일정 종류, 예상 영향) → 피처. 예상 영향이 None 이면 상관없음
#   OTHER(기타)는 뜻이 일정마다 달라서(휴가철 ↓ · 단체 주문 ↑) 사장님이 적은 예상 영향으로 나눈다
#   예상 영향이 UNKNOWN · 비어 있는 기타 일정은 반영하지 않는다 (방향을 모르면 억지로 넣지 않는다)
SCHEDULE_FLAGS = {
    ("EXAM", None): "is_exam",
    ("VACATION", None): "is_vacation",
    ("LOCAL_EVENT", None): "is_local_event",
    ("OTHER", "INCREASE"): "is_other_increase",
    ("OTHER", "DECREASE"): "is_other_decrease",
}
FLAG_COLS = ["is_weekend", "is_holiday", *SCHEDULE_FLAGS.values()]


def add_features(daily: pd.DataFrame, menus: pd.DataFrame, schedules: pd.DataFrame, gap: int = 7) -> pd.DataFrame:
    """daily(store_id, menu_id, date, qty, closed_reason)에 피처 칸을 붙인다

    - daily 는 메뉴별로 날짜가 하루도 빠짐없이 이어져 있어야 한다 (shift(gap) = gap 일 전)
    - 예측할 미래 날짜는 qty 를 비워(NaN) 넣으면 같은 함수로 피처가 만들어진다
    """
    if gap % 7:
        raise ValueError("gap 은 7의 배수여야 같은 요일을 맞출 수 있다")
    df = daily.sort_values(["store_id", "menu_id", "date"], ignore_index=True).copy()

    # 날짜
    df["dow"] = df["date"].dt.dayofweek            # 0 월 ~ 6 일
    df["is_weekend"] = (df["dow"] >= 5).astype(int)
    df["month"] = df["date"].dt.month
    years = range(df["date"].dt.year.min(), df["date"].dt.year.max() + 1)
    kr_holidays = {pd.Timestamp(d) for d in holidays.KR(years=years)}
    df["is_holiday"] = df["date"].isin(kr_holidays).astype(int)

    # 과거 판매: 휴무일 판매(0)는 '안 팔린 것'이 아니라 '문을 닫은 것'이라 평균에서 뺀다 (NaN)
    hist = df["qty"].where(df["closed_reason"].isna())
    g = hist.groupby([df["store_id"], df["menu_id"]])
    df["lag"] = g.shift(gap)
    df["recent_mean"] = g.transform(lambda s: s.shift(gap).rolling(7, min_periods=4).mean())
    same_dow = pd.concat([g.shift(gap + k) for k in (0, 7, 14, 21)], axis=1)
    df["same_dow_mean"] = same_dow.mean(axis=1).where(same_dow.notna().sum(axis=1) >= 2)
    df["base"] = df["same_dow_mean"].fillna(df["recent_mean"]).fillna(df["lag"]).clip(lower=MIN_BASE)
    df["lag_ratio"] = df["lag"] / df["base"]
    df["recent_ratio"] = df["recent_mean"] / df["base"]

    # 메뉴 정보
    df = df.merge(menus[["menu_id", "category", "price"]], on="menu_id", how="left")

    # 일정 (숨김 제외는 data.SCHEDULE_SQL 에서). 같은 날 여러 일정이면 1
    days = schedule_days(schedules)
    for (schedule_type, impact), col in SCHEDULE_FLAGS.items():
        hit = days["schedule_type"] == schedule_type
        if impact:
            hit &= days["expected_impact"] == impact
        on = days.loc[hit, ["store_id", "date"]].drop_duplicates()
        on[col] = 1
        df = df.merge(on, on=["store_id", "date"], how="left")
        df[col] = df[col].fillna(0).astype(int)
    return df


def to_model_input(df: pd.DataFrame, categories: dict[str, list]) -> pd.DataFrame:
    """모델에 넣을 표. category 칸은 학습 때 본 값 목록(categories)으로 고정한다 (학습 · 예측이 같은 번호를 쓰게)"""
    x = df[FEATURES].copy()
    for col in CAT_FEATURES:
        x[col] = pd.Categorical(x[col], categories=categories[col])
    return x


def category_values(df: pd.DataFrame) -> dict[str, list]:
    return {col: sorted(df[col].dropna().unique().tolist()) for col in CAT_FEATURES}


def check_no_leak(daily: pd.DataFrame, menus: pd.DataFrame, schedules: pd.DataFrame,
                  probe: pd.Timestamp, gap: int = 7) -> bool:
    """probe 날짜 피처가 '(gap−1)일 전 ~ 미래' 판매와 무관한지 확인: 그 판매를 마구 바꿔도 probe 날 피처가 그대로여야 한다"""
    before = add_features(daily, menus, schedules, gap)
    changed = daily.copy()
    late = changed["date"] > probe - pd.Timedelta(gap, unit="D")
    changed.loc[late, "qty"] = np.random.default_rng(0).integers(0, 999, late.sum())
    after = add_features(changed, menus, schedules, gap)
    a = before.loc[before["date"] == probe, HISTORY_COLS].reset_index(drop=True)
    b = after.loc[after["date"] == probe, HISTORY_COLS].reset_index(drop=True)
    return a.equals(b)


def main():
    raw = load_raw()
    daily = build_daily(raw)
    df = add_features(daily, raw["menus"], raw["schedules"])

    print("=== 2단계 피처 ===")
    print(f"줄 수: {len(df):,} · 피처 {len(FEATURES)}개: {FEATURES}")
    print("\n[비어 있는(NaN) 비율] 메뉴별 첫 며칠은 과거 판매가 없어서 비어 있다 (LightGBM 은 빈 값을 그대로 다룬다)")
    print(df[["lag", "recent_mean", "same_dow_mean"]].isna().mean().map("{:.2%}".format).to_string())

    print("\n[0/1 피처가 1인 날 수 (매장 × 날짜 기준)]")
    per_day = df.drop_duplicates(["store_id", "date"])
    print(per_day.groupby("store_id")[FLAG_COLS].sum().to_string())

    print("\n[예시: 매장 1 아메리카노 마지막 10일, 1~7일 앞 모델용]")
    sample = df[(df["store_id"] == 1) & (df["menu_id"] == 8)].tail(10)
    print(sample[["date", "qty", "dow", *HISTORY_COLS]].round(2).to_string(index=False))

    print("\n[같은 피처일 때 평균 판매량 — 피처가 실제로 차이를 만드는지]")
    for col in FLAG_COLS:
        m = df.groupby(["store_id", col])["qty"].mean().unstack().round(1)
        if 1 in m.columns:
            print(f"{col:17s} 0일 때 / 1일 때 (매장별): "
                  + " · ".join(f"{s}: {r[0]}→{r[1]}" for s, r in m.iterrows() if not np.isnan(r[1])))

    probe = pd.Timestamp(df["date"].max()) - pd.Timedelta(30, unit="D")
    for gap, name in HORIZONS.items():
        ok = check_no_leak(daily, raw["menus"], raw["schedules"], probe, gap)
        print(f"\n[미래 값 섞임 확인 · {name}] {probe:%Y-%m-%d} 의 {gap - 1}일 전 이후 판매를 바꿔도 그날 피처가 같은가: "
              f"{'✅ 같음' if ok else '❌ 다름'}")
    print("\n날씨: 모델 입력이 아니다 (docs/rules/ai.md 수요 예측)")


if __name__ == "__main__":
    main()
