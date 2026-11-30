"""1단계 재료별 예상 소모량: 메뉴별 예측 판매량 × 레시피 → 날짜 × 재료 (관리 단위)

    python -m nansogong_ml.replenishment.consumption      (bash ml/run.sh consumption)

메뉴 1개를 팔 때 재료를 얼마나 쓰나 (per_unit)
  - 기본 메뉴 레시피 줄: quantity × 주문 유형 비율
      applies_to ALL → 1 · DINE_IN → 매장 비율 · TAKEOUT_DELIVERY → 1 − 매장 비율 (컵 · 뚜껑 같은 포장재)
  - 옵션 레시피 줄: 기본 메뉴 1개당 옵션 평균 선택 수량 × quantity(기본 대비 증감량) × 주문 유형 비율
  - 비율들은 최근 LOOKBACK_DAYS(90)일 판매에서 구한다
  - 날짜 d 에는 valid_from ≤ d 00:00 < valid_to 인 레시피 줄만 쓴다 (valid_to NULL = 끝 없음)
예상 소모량 = Σ 메뉴 예측 판매량 × per_unit
상한 차이  = Σ (메뉴 상한 − 메뉴 예측) × per_unit   ← 여유 재고 계산에 쓴다 (policy.py)
"""
from datetime import timedelta

import numpy as np
import pandas as pd

from nansogong_ml.forecast.data import build_daily, load_raw
from nansogong_ml.forecast.predict import forecast_next_days
from nansogong_ml.replenishment.config import FORECAST_DAYS, LOOKBACK_DAYS
from nansogong_ml.replenishment.data import (KST, load_daily_ledger, load_items, load_option_rates,
                                             load_order_type_shares, load_recipes)


def usage_table(recipes: pd.DataFrame, option_rates: pd.DataFrame, shares: pd.DataFrame) -> pd.DataFrame:
    """기본 메뉴 1개당 재료 사용량 → store_id, menu_id(기본 메뉴), item_id, per_unit, valid_from, valid_to, source"""
    # 주문 유형 비율: 메뉴에 기록이 없으면 그 매장 평균
    store_avg = shares.groupby("store_id")["dine_share"].mean()

    def factor(applies_to: pd.Series, store_id: pd.Series, menu_id: pd.Series) -> np.ndarray:
        dine = menu_id.map(shares.set_index("menu_id")["dine_share"]).fillna(store_id.map(store_avg)).fillna(0.5)
        return np.select([applies_to == "DINE_IN", applies_to == "TAKEOUT_DELIVERY"], [dine, 1 - dine], 1.0)

    base = recipes[recipes["menu_type"] == "MENU"].copy()
    base["per_unit"] = base["quantity"] * factor(base["applies_to"], base["store_id"], base["menu_id"])
    base["source"] = np.where(base["applies_to"] == "ALL", "기본", "기본(" + base["applies_to"] + ")")

    opt = recipes[recipes["menu_type"] == "OPTION"].merge(
        option_rates.rename(columns={"menu_id": "base_menu_id"}), left_on="menu_id", right_on="option_menu_id")
    opt["per_unit"] = opt["rate"] * opt["quantity"] * factor(opt["applies_to"], opt["store_id"], opt["base_menu_id"])
    opt["source"] = "옵션 " + opt["menu_name"] + " (" + (opt["rate"] * 100).round(1).astype(str) + "%)"
    opt["menu_id"] = opt["base_menu_id"]

    cols = ["store_id", "menu_id", "item_id", "per_unit", "valid_from", "valid_to", "source"]
    return pd.concat([base[cols], opt[cols]], ignore_index=True)


def item_consumption(menu_qty: pd.DataFrame, usage: pd.DataFrame) -> pd.DataFrame:
    """메뉴 × 날짜 수량 → 재료 × 날짜 소모량

    menu_qty 칸: store_id, menu_id, date, pred, (선택) upper
    반환: store_id, item_id, date, pred, upper_dev (= Σ (upper − pred) × per_unit)
    """
    m = menu_qty.merge(usage, on=["store_id", "menu_id"])
    day_start = m["date"].dt.tz_localize(KST)
    m = m[(m["valid_from"] <= day_start) & (m["valid_to"].isna() | (day_start < m["valid_to"]))]
    out = m.assign(pred=m["pred"] * m["per_unit"])
    agg = {"pred": "sum"}
    if "upper" in m:
        out["upper_dev"] = (m["upper"] - m["pred"]).clip(lower=0) * m["per_unit"]
        agg["upper_dev"] = "sum"
    return out.groupby(["store_id", "item_id", "date"], as_index=False).agg(agg)


def build_usage(as_of) -> pd.DataFrame:
    start = as_of - timedelta(days=LOOKBACK_DAYS)
    return usage_table(load_recipes(), load_option_rates(start, as_of), load_order_type_shares(start, as_of))


def forecast_consumption(raw: dict | None = None, days: int = FORECAST_DAYS) -> tuple[pd.DataFrame, pd.DataFrame, pd.Timestamp]:
    """다음 days 일 재료별 예상 소모량. → (재료 × 날짜, 사용량 표, as_of 날짜)"""
    raw = raw or load_raw()
    fc = forecast_next_days(days=days, raw=raw)
    as_of = pd.Timestamp(fc["target_date"].min())
    menu_qty = pd.DataFrame({
        "store_id": fc["store_id"], "menu_id": fc["menu_id"], "date": pd.to_datetime(fc["target_date"]),
        "pred": fc["predicted_qty"].astype(float), "upper": fc["upper_qty"].astype(float),
    })
    usage = build_usage(as_of.date())
    return item_consumption(menu_qty, usage), usage, as_of


def main():
    raw = load_raw()
    cons, usage, as_of = forecast_consumption(raw)
    items = load_items().set_index("item_id")
    menus = raw["menus"].set_index("menu_id")["name"]
    stores = raw["stores"].set_index("store_id")["name"]

    print("=== 1단계 재료별 예상 소모량 ===")
    print(f"기준일(as_of) {as_of:%Y-%m-%d} = 판매 데이터 마지막 날 다음 날 · 예측 {cons['date'].min():%m-%d} ~ {cons['date'].max():%m-%d}")
    print(f"옵션 · 주문 유형 비율: {as_of - pd.Timedelta(LOOKBACK_DAYS, unit='D'):%Y-%m-%d} ~ {as_of - pd.Timedelta(1, unit='D'):%Y-%m-%d} 판매로 계산")

    u = usage[usage["store_id"] == 1].copy()
    u["메뉴"] = u["menu_id"].map(menus)
    u["재료"] = u["item_id"].map(items["name"]) + " (" + u["item_id"].map(items["unit"]) + ")"
    print("\n[모닝컵 · 메뉴 1개당 재료 사용량] 옵션 · 포장재는 비율을 곱한 평균값")
    print(u[["메뉴", "재료", "per_unit", "source"]].round(3).sort_values(["메뉴", "재료"]).to_string(index=False))

    for s, g in cons.groupby("store_id"):
        t = g.assign(재료=g["item_id"].map(items["name"]) + " (" + g["item_id"].map(items["unit"]) + ")",
                     날짜=g["date"].dt.strftime("%m-%d"))
        t = t.pivot(index="재료", columns="날짜", values="pred").round(0)
        print(f"\n[{stores[s]}] 날짜 × 재료 예상 소모량 (관리 단위)")
        print(t.to_string())

    # 확인: 실제 판매 × 사용량 표 ≈ 실제 장부 판매 차감? (최근 28일)
    end = as_of.date()
    start = end - timedelta(days=28)
    daily = build_daily(raw)
    actual = daily[(daily["date"] >= pd.Timestamp(start)) & (daily["date"] < pd.Timestamp(end))].rename(columns={"qty": "pred"})
    recipe_based = item_consumption(actual[["store_id", "menu_id", "date", "pred"]], usage)
    ledger = load_daily_ledger(start, end)
    ledger = -ledger[ledger["txn_type"].isin(["SALE", "CANCEL"])].groupby("item_id")["qty"].sum()
    chk = recipe_based.groupby("item_id")["pred"].sum().to_frame("레시피계산").join(ledger.rename("장부차감"), how="outer").fillna(0)
    chk = chk[chk["장부차감"] > 0]
    chk["비율"] = chk["레시피계산"] / chk["장부차감"]
    print(f"\n[확인] 최근 28일 '실제 판매 × 사용량 표' ÷ '장부 판매 차감' (1 에 가까우면 레시피 · 옵션 · 포장 비율 계산이 맞다)")
    print(f"   품목 {len(chk)}개 · 비율 범위 {chk['비율'].min():.3f} ~ {chk['비율'].max():.3f} · 전체 {chk['레시피계산'].sum() / chk['장부차감'].sum():.3f}")
    off = chk[(chk["비율"] - 1).abs() > 0.03]
    if len(off):
        off.index = off.index.map(items["name"])
        print("   3% 넘게 다른 품목:")
        print(off.round(3).to_string())


if __name__ == "__main__":
    main()
