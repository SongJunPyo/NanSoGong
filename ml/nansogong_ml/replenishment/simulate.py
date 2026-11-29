"""5단계 검증: 테스트 90일 동안 이 규칙대로 발주했다면? (데모 데이터, DB 에 쓰지 않는다)

    python -m nansogong_ml.replenishment.simulate      (bash ml/run.sh simulate)

- 시작 재고: 테스트 첫날 00:00 추정 재고 (domain.md 재고 규칙)
- 하루 흐름: 아침에 도착분 입고 → (점검하는 날이면) 발주 판단 → 그날 실제 소모 차감
  · 실제 소모 = 장부의 판매 차감(SALE) + 취소 환원(CANCEL). 폐기 · 손실은 넣지 않는다 (재고 수준이 달라지면 폐기도 달라져서)
  · 재고보다 많이 팔려야 하면 '품절' — 모자란 만큼은 못 판 것으로 보고 재고는 0
  · 발주는 도착 예정일(점검일 + L) 아침에 전량 도착한다고 본다. 실제 지난 발주 기록은 쓰지 않는다
- 예측: 테스트 기간을 빼고 학습한 모델(train.fit_eval). 점검일 d 에서 d~d+6 은 1~7일 모델, d+7~d+13 은 8~14일 모델
  → 점검일까지의 실제 판매만 쓴다 (미래 판매가 섞이지 않는다)
- 비교: '최근 4주 평균 소모량' — 점검일 앞 28일 실제 소모의 하루 평균을 매일 예측값으로, 상한 차이는 1.2816 × 표준편차
- 지표: 품절 발생 일수(품목 × 일), 평균 재고 보유 일수(평균 재고 ÷ 하루 평균 소모), 총 발주 금액(배송비 제외)
"""
import math
from datetime import timedelta

import numpy as np
import pandas as pd

from nansogong_ml.forecast.data import build_daily, load_raw
from nansogong_ml.forecast.features import HORIZONS, add_features
from nansogong_ml.forecast.train import fit_eval, predict_qty
from nansogong_ml.replenishment.config import BASELINE_DAYS, FORECAST_DAYS, REVIEW_DAYS, Z_90
from nansogong_ml.replenishment.consumption import build_usage, item_consumption
from nansogong_ml.replenishment.data import as_of_ts, load_daily_ledger, load_items, load_stock
from nansogong_ml.replenishment.policy import unit_price


def model_item_forecasts(raw: dict, usage: pd.DataFrame, start: pd.Timestamp, end: pd.Timestamp) -> dict:
    """gap 별로 '그 날짜를 예측했을 때' 재료 소모 예측 → {gap: DataFrame(item_id, date, pred, upper_dev)}

    피처는 gap 일 이상 전 판매만 쓰니, 점검일 d 에서 d+k 를 예측한 값은 점검일과 상관없이 날짜 · gap 으로 정해진다
    """
    daily = build_daily(raw)
    future_dates = pd.date_range(daily["date"].max() + pd.Timedelta(1, unit="D"), end)
    future = pd.DataFrame([(s, m, d) for (s, m) in daily[["store_id", "menu_id"]].drop_duplicates().itertuples(index=False)
                           for d in future_dates], columns=["store_id", "menu_id", "date"])
    future["qty"], future["closed_reason"] = np.nan, None
    history = pd.concat([daily, future], ignore_index=True)

    out = {}
    for gap in HORIZONS:
        run = fit_eval(raw, gap)
        feat = add_features(history, raw["menus"], raw["schedules"], gap)
        feat = feat[(feat["date"] >= start) & (feat["date"] <= end) & feat["base"].notna()].copy()
        pred, _, upper = predict_qty(run["models"], feat, run["cats"])
        menu_qty = pd.DataFrame({"store_id": feat["store_id"], "menu_id": feat["menu_id"], "date": feat["date"],
                                 "pred": pred, "upper": upper})
        # 휴무일은 0 (모델을 거치지 않는다)
        closed = feat["closed_reason"].notna().to_numpy()
        menu_qty.loc[closed, ["pred", "upper"]] = 0.0
        out[gap] = item_consumption(menu_qty, usage)
    return out


def run_item(actual: np.ndarray, fc_pred: np.ndarray, fc_dev: np.ndarray, start_stock: float,
             lead: int, pack: float, price: float, review_every: int, safety: str, protect_extra: int = 0) -> dict:
    """품목 하나 시뮬레이션. fc_pred[i, k] = i 번째 날 점검 때 본 i+k 날 예상 소모 (k = 0..13)

    protect_extra: 발주 검토 기준이 L일에 더해 며칠을 더 버티게 할지 (0 = 요청 공식 그대로, 점검 간격을 넣으면 보완 공식)
    """
    n = len(actual)
    stock, pipeline = start_stock, {}
    stockout_days = lost = spend = orders = 0
    end_stock = np.zeros(n)
    for i in range(n):
        stock += pipeline.pop(i, 0.0)
        if i % review_every == 0:
            p, d = fc_pred[i], fc_dev[i]
            combine = (lambda x: np.sqrt((x ** 2).sum())) if safety == "rss" else np.sum
            cover = lead + protect_extra
            rop = p[:cover].sum() + combine(d[:cover])
            target = p[:lead + REVIEW_DAYS].sum() + combine(d[:lead + REVIEW_DAYS])
            incoming_total = sum(pipeline.values())
            within = sum(q for day, q in pipeline.items() if day <= i + lead)
            if stock + incoming_total <= rop:
                qty = math.ceil((target - (stock + within)) / pack - 1e-9)
                if qty > 0:
                    pipeline[i + lead] = pipeline.get(i + lead, 0.0) + qty * pack
                    spend += qty * price
                    orders += 1
        need = actual[i]
        if need > stock + 1e-9:
            stockout_days += 1
            lost += need - max(stock, 0.0)
            stock = 0.0
        else:
            stock -= need
        end_stock[i] = stock
    mean_use = actual.mean()
    return {
        "품절일수": stockout_days,
        "못판비율": lost / actual.sum() if actual.sum() else 0.0,
        "평균재고일수": end_stock.mean() / mean_use if mean_use else np.nan,
        "발주금액": spend, "발주횟수": orders,
    }


def main():
    raw = load_raw()
    last = pd.Timestamp(raw["sales"]["sales_date"].max())
    start = last - pd.Timedelta(89, unit="D")           # 테스트 90일 (forecast.train 과 같은 기간)
    days = pd.date_range(start, last)
    end = last + pd.Timedelta(FORECAST_DAYS - 1, unit="D")

    usage = build_usage(start.date())                    # 시작일 앞 90일 판매로 만든 사용량 표
    fc = model_item_forecasts(raw, usage, start, end)
    ledger = load_daily_ledger((start - pd.Timedelta(BASELINE_DAYS, unit="D")).date(), (last + pd.Timedelta(1, unit="D")).date())
    use = -ledger[ledger["txn_type"].isin(["SALE", "CANCEL"])].groupby(["item_id", "date"])["qty"].sum()
    items = load_items().merge(load_stock(as_of_ts(start.date())), on="item_id")
    stores = raw["stores"].set_index("store_id")["name"]

    all_days = pd.date_range(start - pd.Timedelta(BASELINE_DAYS, unit="D"), last)
    # (예상 소모, 여유 재고 합치는 법, 며칠마다 점검, 검토 기준에 더할 날 수)
    #   A. 요청 공식: 검토 기준 = L일 치 — 점검 사이에 재고가 기준 아래로 떨어지는 동안은 대비가 없다
    #   B. 보완 공식: 검토 기준 = (L + 점검 간격)일 치 — 다음 점검 · 도착까지 버틸 양
    scenarios = {
        "A 요청공식 · 예측 + RSS · 매일": ("model", "rss", 1, 0),
        "A 요청공식 · 예측 + 단순합 · 매일": ("model", "sum", 1, 0),
        "A 요청공식 · 4주평균 + RSS · 매일": ("baseline", "rss", 1, 0),
        "A 요청공식 · 예측 + RSS · 7일마다": ("model", "rss", REVIEW_DAYS, 0),
        "B 보완공식 · 예측 + RSS · 매일": ("model", "rss", 1, 1),
        "B 보완공식 · 예측 + 단순합 · 매일": ("model", "sum", 1, 1),
        "B 보완공식 · 4주평균 + RSS · 매일": ("baseline", "rss", 1, 1),
        "B 보완공식 · 예측 + RSS · 7일마다": ("model", "rss", REVIEW_DAYS, REVIEW_DAYS),
    }
    rows = []
    for _, it in items.iterrows():
        if pd.isna(it["stock"]) or pd.isna(it["lead_time_days"]) or pd.isna(it["pack_size"]):
            continue
        hist = use.get(it["item_id"], pd.Series(dtype=float)).reindex(all_days, fill_value=0.0).to_numpy()
        actual = hist[BASELINE_DAYS:]
        n, lead = len(days), int(it["lead_time_days"])
        price, _ = unit_price(it)
        # 모델 예측: [점검일 i, k] → i+k 날, k ≤ 6 은 gap7 · 그 뒤는 gap14
        grids = {}
        for gap, f in fc.items():
            s = f[f["item_id"] == it["item_id"]].set_index("date")
            grids[gap] = (s["pred"].reindex(pd.date_range(start, end), fill_value=0.0).to_numpy(),
                          s["upper_dev"].reindex(pd.date_range(start, end), fill_value=0.0).to_numpy())
        m_pred, m_dev = np.zeros((n, FORECAST_DAYS)), np.zeros((n, FORECAST_DAYS))
        for i in range(n):
            for k in range(FORECAST_DAYS):
                g = 7 if k < 7 else 14
                m_pred[i, k], m_dev[i, k] = grids[g][0][i + k], grids[g][1][i + k]
        # 최근 4주 평균: 점검일 앞 28일 실제 소모
        b_pred, b_dev = np.zeros((n, FORECAST_DAYS)), np.zeros((n, FORECAST_DAYS))
        for i in range(n):
            window = hist[i:i + BASELINE_DAYS]
            b_pred[i, :], b_dev[i, :] = window.mean(), Z_90 * window.std(ddof=1)
        for name, (src, safety, every, extra) in scenarios.items():
            p, d = (m_pred, m_dev) if src == "model" else (b_pred, b_dev)
            r = run_item(actual, p, d, float(it["stock"]), lead, float(it["pack_size"]), price, every, safety, extra)
            rows.append({"방식": name, "store_id": it["store_id"], "품목": it["name"], **r})
    res = pd.DataFrame(rows)

    print("=== 5단계 검증 시뮬레이션 (데모 데이터 · 테스트 90일) ===")
    print(f"기간 {start:%Y-%m-%d} ~ {last:%Y-%m-%d} · 품목 {res['품목'].count() // len(scenarios)}개 · 배송 기간 1일 · 검토 주기 {REVIEW_DAYS}일")
    summary = res.groupby("방식", sort=False).agg(
        품절일수_합=("품절일수", "sum"), 품절난_품목=("품절일수", lambda s: (s > 0).sum()),
        못판비율=("못판비율", "mean"), 평균재고일수=("평균재고일수", "median"),
        총발주금액=("발주금액", "sum"), 발주횟수=("발주횟수", "sum"))
    summary["못판비율"] = summary["못판비율"].map("{:.2%}".format)
    summary["평균재고일수"] = summary["평균재고일수"].round(1)
    summary["총발주금액"] = summary["총발주금액"].map("{:,.0f}원".format)
    print("\n[전체] 품절일수_합 = 품목 × 날 (품목 36개 × 90일 = 3,240 중) · 평균재고일수 = 품목별 값의 중앙값")
    print(summary.to_string())

    by_store = res.groupby(["방식", "store_id"], sort=False).agg(품절일수=("품절일수", "sum"), 평균재고일수=("평균재고일수", "median"),
                                                              발주금액=("발주금액", "sum")).reset_index()
    by_store["매장"] = by_store["store_id"].map(stores)
    t = by_store.pivot(index="방식", columns="매장", values=["품절일수", "평균재고일수", "발주금액"])
    print("\n[매장별]")
    print(t.round(1).to_string())

    main_case = res[res["방식"] == "B 보완공식 · 예측 + RSS · 매일"]
    worst = main_case.sort_values("품절일수", ascending=False).head(5)
    print("\n[B 보완공식 · 예측 + RSS · 매일 점검 — 품절이 가장 많은 품목]")
    print(worst.assign(매장=worst["store_id"].map(stores))[["매장", "품목", "품절일수", "못판비율", "평균재고일수", "발주횟수"]]
          .round(3).to_string(index=False))


if __name__ == "__main__":
    main()
