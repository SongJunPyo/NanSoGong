"""2단계 현재 재고 · 입고 예정

    python -m nansogong_ml.replenishment.stock      (bash ml/run.sh stock)

현재 재고 (docs/rules/domain.md 재고 규칙 그대로, Spring InventoryTransactionRepository 와 같은 계산)
  = as_of 이하 가장 최근 기준점(초기 재고 · 실사) 수량 + 기준 시각 '초과' ~ as_of 이하에 발생한 장부 변동 합
  기준점이 없으면 '미설정'(NULL) → 발주 추천에서 뺀다. 음수여도 0으로 자르지 않는다 (실사가 필요하다는 신호)
입고 예정 = 끝나지 않은 발주의 남은 수량 (data.load_incoming)
  도착 예정일이 as_of 보다 앞이면 '도착 지연' (그래도 곧 올 것으로 보고 입고 예정에 넣는다)
"""
import pandas as pd

from nansogong_ml.forecast.data import load_raw
from nansogong_ml.replenishment.data import as_of_ts, load_incoming, load_items, load_stock


def incoming_by_item(incoming: pd.DataFrame, as_of: pd.Timestamp, lead_days: pd.Series) -> pd.DataFrame:
    """품목별 입고 예정 합계 → item_id, incoming_total, incoming_within_lead, delayed

    incoming_within_lead: 도착 예정일 ≤ as_of + L (배송 기간 안에 도착, 지연분 포함). 도착일이 없으면 넣지 않는다
    delayed: 남은 수량이 있는데 도착 예정일이 이미 지남
    """
    inc = incoming[incoming["remaining"] > 0].copy()
    lead = inc["item_id"].map(lead_days)
    inc["within"] = inc["expected_arrival"].notna() & (inc["expected_arrival"] <= as_of + pd.to_timedelta(lead, unit="D"))
    inc["delayed"] = inc["expected_arrival"].notna() & (inc["expected_arrival"] < as_of)
    return inc.groupby("item_id").agg(
        incoming_total=("remaining", "sum"),
        incoming_within_lead=("remaining", lambda s: s[inc.loc[s.index, "within"]].sum()),
        delayed=("delayed", "any"),
        earliest_arrival=("expected_arrival", "min"),
    )


def stock_position(as_of: pd.Timestamp, items: pd.DataFrame | None = None) -> pd.DataFrame:
    """품목별 현재 재고 + 입고 예정 (as_of = 날짜, 그 날 00:00 기준)"""
    items = items if items is not None else load_items()
    stock = load_stock(as_of_ts(as_of))
    inc = incoming_by_item(load_incoming(), as_of, items.set_index("item_id")["lead_time_days"])
    out = items.merge(stock, on="item_id", how="left").merge(inc, on="item_id", how="left")
    out[["incoming_total", "incoming_within_lead"]] = out[["incoming_total", "incoming_within_lead"]].fillna(0.0)
    out["delayed"] = out["delayed"].eq(True)
    return out


def main():
    raw = load_raw()
    as_of = pd.Timestamp(raw["sales"]["sales_date"].max()) + pd.Timedelta(1, unit="D")
    pos = stock_position(as_of)
    stores = raw["stores"].set_index("store_id")["name"]
    incoming = load_incoming()

    print("=== 2단계 현재 재고 · 입고 예정 ===")
    print(f"기준 시각: {as_of:%Y-%m-%d} 00:00 (판매 데이터 마지막 날 다음 날)")
    print(f"\n[끝나지 않은 발주] {incoming['purchase_order_id'].nunique()}건 · 줄 {len(incoming)}개 · 남은 수량이 있는 줄 {(incoming['remaining'] > 0).sum()}개")
    if len(incoming):
        show = incoming[["purchase_order_id", "store_id", "status", "expected_arrival", "item_id", "line_status",
                         "quantity", "normal_qty", "units_per_order", "remaining"]]
        print(show.to_string(index=False))
        print("   → 줄 상태가 RECEIVED · REJECTED · CLOSED_REMAINING 이면 남은 수량 0 (파손 · 오배송분이 '올 것'으로 남지 않게)")

    for s, g in pos.groupby("store_id"):
        t = pd.DataFrame({
            "품목": g["name"], "단위": g["unit"],
            "현재 재고": g["stock"].round(0),
            "기준점": g["base_type"].fillna("없음") + " " + pd.to_datetime(g["base_at"]).dt.tz_convert("Asia/Seoul").dt.strftime("%m-%d").fillna(""),
            "입고 예정": g["incoming_total"].round(0),
            "도착 지연": g["delayed"].map({True: "⚠️", False: ""}),
        })
        print(f"\n[{stores[s]}]")
        print(t.to_string(index=False))
    unset = pos[pos["stock"].isna()]
    negative = pos[pos["stock"] < 0]
    print(f"\n재고 미설정(기준점 없음) 품목: {len(unset)}개 · 음수 재고(실사 필요) 품목: {len(negative)}개")


if __name__ == "__main__":
    main()
