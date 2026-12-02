"""LightGBM 수요 예측 계산 (lgbm-v2). pandas · numpy · lightgbm · holidays 만 쓴다 (FastAPI · pydantic 없이 테스트할 수 있게).

학습 코드(ml/nansogong_ml/forecast/features.py · train.py · predict.py)와 **같은 방식**으로 피처를 만든다. 바꾸면 학습과 예측이 어긋난다.
- 모델은 두 벌: 1~7일 앞(gap 7) · 8~14일 앞(gap 14). '며칠 앞'은 분석 기간 마지막 날(history_to) 기준
- 과거 판매 피처는 예측일보다 gap 일 이상 앞선 판매만 쓴다: lag · 최근 7일 평균 · 같은 요일 4번 평균(→ base)
- 모델은 '기준값(base)의 몇 배'를 배웠다: 예측 = base × 모델 배수, 하한 · 상한 = 분위 모델 배수 × base
- 휴무일(정기 · 임시)은 모델을 거치지 않고 0 (drivers.closed = true, method 는 그 메뉴의 방식). 과거 휴무일 판매는 평균에서 뺀다
- 학습에 없던 매장 · 메뉴는 모델 대신 기준값(같은 요일 최근 평균)으로 예측한다 (#201: 처음 보는 매장에서 모델이 기준값보다 나쁨)
- 판매를 받은 날이 MIN_RECEIVED_DAYS 미만이거나, 영업일 중 base 를 못 만든 날이 있으면 그 메뉴는 예측하지 않는다 (0 으로 채우지 않음)
"""

import json
from dataclasses import dataclass, field
from datetime import date, timedelta
from pathlib import Path

import holidays
import lightgbm as lgb
import numpy as np
import pandas as pd

GAPS = (7, 14)                  # 모델 두 벌. 며칠 앞이 이 값 이하인 가장 작은 gap 의 모델을 쓴다
MAX_DAYS_AHEAD = 14             # 분석 기간 마지막 날 + 14일까지만 예측한다 (그 뒤는 학습하지 않았다)
MIN_RECEIVED_DAYS = 14          # 메뉴별로 판매를 받은 날이 이보다 적으면 예측하지 않는다 (#201)
MIN_BASE = 0.5                  # base 가 0 이면 비율 · log 를 못 구한다 → 최소 0.5개로 본다 (features.py 와 같음)
CAT_FEATURES = ("store_id", "menu_id", "category")
# (일정 종류, 예상 영향) → 피처. 예상 영향이 None 이면 상관없음 (features.py SCHEDULE_FLAGS 와 같음)
SCHEDULE_FLAGS = {
    ("EXAM", None): "is_exam",
    ("VACATION", None): "is_vacation",
    ("LOCAL_EVENT", None): "is_local_event",
    ("OTHER", "INCREASE"): "is_other_increase",
    ("OTHER", "DECREASE"): "is_other_decrease",
}
DRIVER_SCHEDULE_TYPES = {"EXAM", "VACATION", "LOCAL_EVENT", "OTHER", "TEMP_CLOSURE"}
DOW_KO = "월화수목금토일"
# 사장님에게 보여 줄 요인 (predict.py FACTOR_LABELS 와 같음). 매장 · 메뉴 · 과거 판매량은 '메뉴 크기'라 요인으로 보여 주지 않는다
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


class ModelLoadError(Exception):
    """모델 파일이 없거나 모양이 다르다 (서버가 뜰 때)."""


@dataclass(frozen=True)
class Schedule:
    schedule_id: int
    schedule_type: str              # EXAM · VACATION · LOCAL_EVENT · OTHER · TEMP_CLOSURE
    start: date
    end: date
    expected_impact: str | None = None   # OTHER 만: INCREASE · DECREASE (UNKNOWN · 빈 값은 피처로 쓰지 않는다)


@dataclass(frozen=True)
class MenuInput:
    menu_id: int
    category: str | None
    sales: dict[date, int | None]   # 분석 기간의 모든 날. None = 판매 기록을 받지 못함


@dataclass(frozen=True)
class StoreInput:
    store_id: int
    history_from: date
    history_to: date
    targets: list[date]
    closed: set[date] = field(default_factory=set)          # 휴무일 (정기 · 임시, 계약 calendar[].closed). 분석 기간 + 예측 기간
    schedules: list[Schedule] = field(default_factory=list)  # 숨긴 일정은 빼고 넣는다


@dataclass
class Point:
    target_date: date
    predicted: float
    lower: float | None
    upper: float | None
    drivers: dict


@dataclass
class MenuResult:
    menu_id: int
    points: list[Point] | None      # None = 예측하지 않음 (INSUFFICIENT_DATA)


@dataclass
class Model:
    version: str                    # 응답 modelVersion (고정 이름, 예: lgbm-v2)
    trained_until: str              # 학습 데이터 마지막 날 (drivers.trainedUntil)
    features: list[str]
    boosters: dict[int, dict[str, lgb.Booster]]      # gap → point · lower · upper
    categories: dict[int, dict[str, list]]           # gap → 학습 때 본 분류 값 (store_id · menu_id · category)

    @classmethod
    def load(cls, directory: Path, version: str) -> "Model":
        """ai/models/<version>/ 의 meta.json + gap7 · gap14 의 point · lower · upper .txt"""
        try:
            meta = json.loads((directory / "meta.json").read_text(encoding="utf-8"))
            boosters = {
                gap: {name: lgb.Booster(model_file=str(directory / f"gap{gap}" / f"{name}.txt")) for name in ("point", "lower", "upper")}
                for gap in GAPS
            }
            categories = {gap: meta["horizons"][str(gap)]["categories"] for gap in GAPS}
            trained_until = meta["dataUntil"]
            features = meta["features"]
        except (OSError, KeyError, ValueError, lgb.basic.LightGBMError) as exc:
            raise ModelLoadError(f"모델 파일을 읽지 못했습니다: {directory}") from exc
        if not features or any(b.feature_name() != features for g in boosters.values() for b in g.values()):
            raise ModelLoadError("meta.json 의 피처와 모델 파일의 피처가 다릅니다")
        return cls(version=version, trained_until=trained_until, features=features, boosters=boosters, categories=categories)


def gap_for(days_ahead: int) -> int:
    return min(g for g in GAPS if g >= days_ahead)


def _frame(store: StoreInput, menus: list[MenuInput]) -> pd.DataFrame:
    """메뉴 × 날짜(분석 시작 ~ 마지막 예측일, 빈 날 없이). qty: 판매(미수신 · 빈 날 · 예측일 = NaN), closed: 휴무일이면 True"""
    last = max(store.targets)
    dates = pd.date_range(store.history_from, last, freq="D")
    rows = []
    for menu in menus:
        for d in dates:
            day = d.date()
            qty = menu.sales.get(day) if day <= store.history_to else None
            rows.append((menu.menu_id, menu.category, d, np.nan if qty is None else float(qty), day in store.closed))
    df = pd.DataFrame(rows, columns=["menu_id", "category", "date", "qty", "closed"])
    df["store_id"] = store.store_id
    return df


def _schedule_flags(df: pd.DataFrame, schedules: list[Schedule]) -> pd.DataFrame:
    for col in SCHEDULE_FLAGS.values():
        df[col] = 0
    for s in schedules:
        for (kind, impact), col in SCHEDULE_FLAGS.items():
            if s.schedule_type == kind and (impact is None or s.expected_impact == impact):
                on = (df["date"].dt.date >= s.start) & (df["date"].dt.date <= s.end)
                df.loc[on, col] = 1
    return df


def add_features(df: pd.DataFrame, schedules: list[Schedule], gap: int) -> pd.DataFrame:
    """features.add_features 와 같은 계산 (매장 하나)."""
    df = df.sort_values(["menu_id", "date"], ignore_index=True).copy()
    df["dow"] = df["date"].dt.dayofweek
    df["is_weekend"] = (df["dow"] >= 5).astype(int)
    df["month"] = df["date"].dt.month
    years = range(df["date"].dt.year.min(), df["date"].dt.year.max() + 1)
    kr_holidays = {pd.Timestamp(d) for d in holidays.KR(years=years)}
    df["is_holiday"] = df["date"].isin(kr_holidays).astype(int)

    hist = df["qty"].where(~df["closed"])                  # 휴무일 판매(0)는 '문을 닫은 것'이라 평균에서 뺀다
    g = hist.groupby(df["menu_id"])
    df["lag"] = g.shift(gap)
    df["recent_mean"] = g.transform(lambda s: s.shift(gap).rolling(7, min_periods=4).mean())
    same_dow = pd.concat([g.shift(gap + k) for k in (0, 7, 14, 21)], axis=1)
    df["same_dow_mean"] = same_dow.mean(axis=1).where(same_dow.notna().sum(axis=1) >= 2)
    df["same_dow_min"] = same_dow.min(axis=1)
    df["same_dow_max"] = same_dow.max(axis=1)
    df["base"] = df["same_dow_mean"].fillna(df["recent_mean"]).fillna(df["lag"]).clip(lower=MIN_BASE)
    df["lag_ratio"] = df["lag"] / df["base"]
    df["recent_ratio"] = df["recent_mean"] / df["base"]
    return _schedule_flags(df, schedules)


def _model_input(df: pd.DataFrame, features: list[str], categories: dict[str, list]) -> pd.DataFrame:
    """train.to_model_input 과 같음: 분류 칸은 학습 때 본 값 목록으로 고정 (처음 보는 값은 NaN)."""
    x = df[features].copy()
    for col in CAT_FEATURES:
        if col in x:
            x[col] = pd.Categorical(x[col], categories=categories[col])
    return x


def _factors(row: pd.Series, contrib: np.ndarray, features: list[str]) -> dict[str, float]:
    found = []
    for col, label_of in FACTOR_LABELS.items():
        label = label_of(row[col])
        effect = float(np.expm1(contrib[features.index(col)]))    # log 기여도 → 몇 % 올리고 내렸나
        if label and abs(effect) >= 0.03:
            found.append((label, round(effect, 2)))
    found.sort(key=lambda f: -abs(f[1]))
    return dict(found[:3])


def predict(model: Model, store: StoreInput, menus: list[MenuInput]) -> list[MenuResult]:
    """menus 와 같은 순서 · 같은 개수로 돌려준다."""
    if not store.targets:
        return [MenuResult(m.menu_id, None) for m in menus]
    if (max(store.targets) - store.history_to).days > MAX_DAYS_AHEAD or min(store.targets) <= store.history_to:
        raise ValueError(f"예측일은 분석 기간 마지막 날 다음 날부터 {MAX_DAYS_AHEAD}일 안이어야 합니다")

    base_frame = _frame(store, menus)
    schedule_ids = {
        d: sorted(s.schedule_id for s in store.schedules if s.schedule_type in DRIVER_SCHEDULE_TYPES and s.start <= d <= s.end)
        for d in store.targets
    }
    received = {m.menu_id: sum(1 for d, q in m.sales.items() if q is not None and store.history_from <= d <= store.history_to) for m in menus}
    points: dict[int, dict[date, Point]] = {m.menu_id: {} for m in menus}
    failed: set[int] = {m for m, n in received.items() if n < MIN_RECEIVED_DAYS}
    data_until = store.history_to.isoformat()

    for gap in GAPS:
        days = [t for t in store.targets if gap_for((t - store.history_to).days) == gap]
        if not days:
            continue
        cats = model.categories[gap]
        feat = add_features(base_frame, store.schedules, gap)
        feat = feat[feat["date"].dt.date.isin(days)].reset_index(drop=True)
        open_ = ~feat["closed"]
        known = feat["menu_id"].isin(cats["menu_id"]) & (store.store_id in cats["store_id"])
        use_model = open_ & known & feat["base"].notna()

        pred = np.full(len(feat), np.nan)
        lower = np.full(len(feat), np.nan)
        upper = np.full(len(feat), np.nan)
        contrib = np.zeros((len(feat), len(model.features) + 1))
        if use_model.any():
            rows = feat[use_model]
            x = _model_input(rows, model.features, cats)
            base = rows["base"].to_numpy()
            b = model.boosters[gap]
            p = np.exp(b["point"].predict(x, raw_score=True) + np.log(base))
            lo = b["lower"].predict(x) * base
            hi = b["upper"].predict(x) * base
            # train.interval: 하한 ≤ 예측 ≤ 상한, 0 이상 (두 분위 모델을 따로 학습해 가끔 순서가 뒤바뀐다)
            pred[use_model] = p
            lower[use_model] = np.clip(np.minimum.reduce([lo, hi, p]), 0, None)
            upper[use_model] = np.maximum.reduce([lo, hi, p])
            contrib[use_model.to_numpy()] = b["point"].predict(x, pred_contrib=True)

        for i, row in feat.iterrows():
            menu_id, day = int(row["menu_id"]), row["date"].date()
            sched = schedule_ids.get(day, [])
            if row["closed"]:
                # 휴무일도 그 메뉴의 방식(method)을 넣는다 (#201 계약: 모든 예측 줄에 drivers.method)
                method = ({"method": "MODEL"} if known.iloc[i] else {"method": "BASELINE", "reason": "NOT_IN_MODEL"})
                trained = {"trainedUntil": model.trained_until} if known.iloc[i] else {}
                points[menu_id][day] = Point(day, 0.0, 0.0, 0.0, {**method, "closed": True, "scheduleIds": sched,
                                                                   "dataUntil": data_until, **trained})
            elif pd.isna(row["base"]) or (not use_model.iloc[i] and pd.isna(row["same_dow_mean"])):
                # 영업일인데 출발점을 못 만들었다 (모델: base, 기준값: 같은 요일 2번 이상) → 메뉴 전체를 예측하지 않는다
                failed.add(menu_id)
            elif use_model.iloc[i]:
                points[menu_id][day] = Point(day, float(pred[i]), float(lower[i]), float(upper[i]), {
                    "method": "MODEL", "baseQty": round(float(row["base"]), 1),
                    "factors": _factors(row, contrib[i], model.features), "scheduleIds": sched,
                    "dataUntil": data_until, "trainedUntil": model.trained_until})
            else:
                # 학습에 없는 매장 · 메뉴: 같은 요일 최근 평균 (하한 · 상한 = 그 날들의 최솟값 · 최댓값)
                points[menu_id][day] = Point(day, float(row["same_dow_mean"]), float(row["same_dow_min"]), float(row["same_dow_max"]), {
                    "method": "BASELINE", "reason": "NOT_IN_MODEL", "baseQty": round(float(row["same_dow_mean"]), 1),
                    "scheduleIds": sched, "dataUntil": data_until})

    return [
        MenuResult(m.menu_id, None if m.menu_id in failed else [points[m.menu_id][d] for d in store.targets])
        for m in menus
    ]
