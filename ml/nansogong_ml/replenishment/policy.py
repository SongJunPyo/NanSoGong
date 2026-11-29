"""3 · 4단계 재고 운영 기준(UF-09) · 추천 발주 수량(UF-12) 미리보기 — DB 에 쓰지 않는다

    python -m nansogong_ml.replenishment.policy      (bash ml/run.sh policy)

L = 주 공급처 배송 기간(lead_time_days), R = 검토 주기(config.REVIEW_DAYS = 7)
발주 검토 기준(reorder_point) = 앞으로 (L+E)일 예상 소모량 + 여유 재고((L+E)일), E = 다음 점검까지 날 수(매일 점검 = 1)
목표 확보 수량(target_qty)    = 앞으로 L+R일 예상 소모량 + 여유 재고(L+R일)
여유 재고 = 날마다 (상한 − 예측) 소모량을 합친 값. 두 가지로 계산해 비교한다
  - 제곱합의 제곱근(RSS, 기본값): √Σ(날별 차이²) — 날마다 '많이 팔리는 날'이 다 겹치지는 않는다고 보고 합친다
  - 단순 합: Σ 날별 차이 — 모든 날이 동시에 상한만큼 팔린다고 본다 (과하게 잡힌다)
추천 발주
  - 대상: (현재 재고 + 입고 예정 전체) ≤ reorder_point
  - 필요량 = target_qty − (현재 재고 + 배송 기간 안에 도착하는 입고 예정)
  - 추천 수량(구매 단위) = ceil(필요량 ÷ pack_size). 필요량 ≤ 0 이면 0
  - 빼는 품목: 재고 미설정(기준점 없음) · 사용 중지 · 공급처 · 배송 기간 · 구매 단위 없음 · L+R 이 예측 기간(14일)보다 김
"""
import json
import math

import numpy as np
import pandas as pd

from nansogong_ml.forecast.data import load_raw
from nansogong_ml.replenishment.config import FORECAST_DAYS, REORDER_EXTRA_DAYS, REVIEW_DAYS
from nansogong_ml.replenishment.consumption import forecast_consumption
from nansogong_ml.replenishment.data import load_items
from nansogong_ml.replenishment.stock import stock_position


def window_sums(pred: np.ndarray, dev: np.ndarray, days: int) -> tuple[float, float, float]:
    """앞에서 days 일 → (예상 소모량 합, 여유 재고 RSS, 여유 재고 단순 합)"""
    p, d = pred[:days], dev[:days]
    return float(p.sum()), float(np.sqrt((d ** 2).sum())), float(d.sum())


def item_policy(daily: pd.DataFrame, lead_days: int, review_days: int = REVIEW_DAYS,
                extra_days: int = REORDER_EXTRA_DAYS) -> dict:
    """한 품목의 날짜순 예상 소모량(pred) · 상한 차이(upper_dev) → 운영 기준

    발주 검토 기준은 (L + extra_days)일 치 (config.REORDER_EXTRA_DAYS 설명)
    """
    pred, dev = daily["pred"].to_numpy(), daily["upper_dev"].to_numpy()
    d_l, ss_l, ss_l_sum = window_sums(pred, dev, lead_days + extra_days)
    d_lr, ss_lr, ss_lr_sum = window_sums(pred, dev, lead_days + review_days)
    return {
        "demand_l": d_l, "demand_lr": d_lr,
        "safety_l": ss_l, "safety_lr": ss_lr, "safety_l_sum": ss_l_sum, "safety_lr_sum": ss_lr_sum,
        "reorder_point": d_l + ss_l, "target_qty": d_lr + ss_lr,
        "reorder_point_sum": d_l + ss_l_sum, "target_qty_sum": d_lr + ss_lr_sum,
    }


def exclusion_reason(item: pd.Series, review_days: int = REVIEW_DAYS) -> str | None:
    if not item["is_active"]:
        return "사용 중지"
    if pd.isna(item["stock"]):
        return "재고 미설정 (초기 재고 · 실사 없음)"
    if pd.isna(item["default_supplier_id"]):
        return "주 공급처 없음"
    if pd.isna(item["lead_time_days"]):
        return "배송 기간 미설정"
    if pd.isna(item["pack_size"]):
        return "구매 단위 크기(pack_size) 없음"
    if item["lead_time_days"] + max(review_days, REORDER_EXTRA_DAYS) > FORECAST_DAYS:
        return f"배송 기간 + 검토 주기가 예측 기간({FORECAST_DAYS}일)보다 김"
    return None


def recommend(item: pd.Series, policy: dict) -> dict:
    """한 품목 추천 발주. 발주 대상이 아니면 qty 0"""
    position_all = item["stock"] + item["incoming_total"]
    trigger = position_all <= policy["reorder_point"]
    need = policy["target_qty"] - (item["stock"] + item["incoming_within_lead"])
    qty = math.ceil(need / item["pack_size"] - 1e-9) if trigger and need > 0 else 0
    return {"trigger": bool(trigger), "need": need, "order_qty": qty}


def unit_price(item: pd.Series) -> tuple[float, str]:
    """구매 단위 1개 가격: 최근 발주 단가가 있으면 그것, 없으면 관리 단위 원가 × pack_size"""
    if pd.notna(item["last_unit_price"]):
        return float(item["last_unit_price"]), "최근 발주 단가"
    if pd.notna(item["unit_cost"]):
        return float(item["unit_cost"] * item["pack_size"]), "원가 × 구매 단위 크기"
    return float("nan"), "단가 없음"


def build_preview(raw: dict | None = None) -> tuple[pd.DataFrame, pd.DataFrame, pd.Timestamp]:
    """→ (품목별 계산 결과 전체, 제외 품목, as_of)"""
    raw = raw or load_raw()
    cons, _, as_of = forecast_consumption(raw)
    items = stock_position(as_of, load_items())
    rows, excluded = [], []
    for _, it in items.iterrows():
        reason = exclusion_reason(it)
        if reason:
            excluded.append({"store_id": it["store_id"], "item_id": it["item_id"], "품목": it["name"], "제외 사유": reason})
            continue
        daily = cons[cons["item_id"] == it["item_id"]].sort_values("date")
        if daily.empty:  # 이 품목을 쓰는 메뉴가 예측에 없다
            daily = pd.DataFrame({"pred": np.zeros(FORECAST_DAYS), "upper_dev": np.zeros(FORECAST_DAYS)})
        pol = item_policy(daily, int(it["lead_time_days"]))
        rec = recommend(it, pol)
        price, price_src = unit_price(it)
        arrival = as_of + pd.Timedelta(int(it["lead_time_days"]), unit="D")
        basis = {  # 근거 (화면 표시용, camelCase) — policy_basis 에 넣을 모양의 예
            "expectedUseReorderDays": round(pol["demand_l"], 1),
            "expectedUseTargetDays": round(pol["demand_lr"], 1),
            "safetyStock": round(pol["safety_lr"], 1),
            "incoming": round(it["incoming_total"], 1),
            "incomingWithinLead": round(it["incoming_within_lead"], 1),
            "leadTimeDays": int(it["lead_time_days"]), "reviewDays": REVIEW_DAYS, "reorderExtraDays": REORDER_EXTRA_DAYS,
            "reorderPoint": round(pol["reorder_point"], 1), "targetQty": round(pol["target_qty"], 1),
            "safetyMethod": "rss", "dataUntil": f"{as_of - pd.Timedelta(1, unit='D'):%Y-%m-%d}",
        }
        rows.append({
            **it.to_dict(), **pol, **rec,
            "unit_price": price, "price_source": price_src,
            "total": rec["order_qty"] * price if rec["order_qty"] else 0.0,
            "arrival": arrival, "basis": json.dumps(basis, ensure_ascii=False),
        })
    return pd.DataFrame(rows), pd.DataFrame(excluded), as_of


def main():
    raw = load_raw()
    res, excluded, as_of = build_preview(raw)
    stores = raw["stores"].set_index("store_id")["name"]

    print("=== 3단계 재고 운영 기준 (UF-09) ===")
    print(f"기준일 {as_of:%Y-%m-%d} · 검토 주기 R = {REVIEW_DAYS}일 · 배송 기간 L = 공급처 값 (데모는 모두 {res['lead_time_days'].unique().tolist()}일)"
          f" · 검토 기준 = (L + {REORDER_EXTRA_DAYS})일 치 (보완 공식: 배송 기간 + 다음 점검까지)")
    for s, g in res.groupby("store_id"):
        t = pd.DataFrame({
            "품목": g["name"] + " (" + g["unit"] + ")",
            "L+1일 소모": g["demand_l"].round(0), "L+R일 소모": g["demand_lr"].round(0),
            "여유(검토)": g["safety_l"].round(0), "여유(목표)": g["safety_lr"].round(0),
            "검토기준 우리": g["reorder_point"].round(0), "검토기준 DB": g["db_reorder_point"].round(0),
            "차이": (g["reorder_point"] / g["db_reorder_point"] - 1).map("{:+.0%}".format),
            "목표 우리": g["target_qty"].round(0), "목표 DB": g["db_target_qty"].round(0),
            "차이 ": (g["target_qty"] / g["db_target_qty"] - 1).map("{:+.0%}".format),
        })
        print(f"\n[{stores[s]}] 여유 재고 = 제곱합의 제곱근 · DB = 데모에 이미 들어 있는 값 (비교용, 쓰지 않음) · 차이 = 우리 ÷ DB − 1")
        print(t.to_string(index=False))
    print(f"\n[DB 데모 값 대비 (중앙값)] 검토 기준 {(res['reorder_point'] / res['db_reorder_point']).median() - 1:+.0%} · "
          f"목표 확보 수량 {(res['target_qty'] / res['db_target_qty']).median() - 1:+.0%}")
    ratio = (res["safety_lr_sum"] / res["safety_lr"].where(res["safety_lr"] > 0)).median()
    print(f"참고: 여유 재고를 단순 합으로 잡으면 RSS 의 {ratio:.2f}배 · 목표 확보 수량 기준 차이 "
          f"{(res['target_qty_sum'] / res['target_qty']).median() - 1:.0%}")

    print("\n=== 4단계 추천 발주 수량 (UF-12) 미리보기 — 발주를 만들지 않음 ===")
    rec = res[res["order_qty"] > 0]
    for s, g in rec.groupby("store_id"):
        t = pd.DataFrame({
            "품목": g["name"],
            "현재 재고": g["stock"].round(0).astype(int).astype(str) + g["unit"],
            "추천 수량": g["order_qty"].astype(str) + g["purchase_unit"].fillna("개") + " (" + (g["order_qty"] * g["pack_size"]).round(0).astype(int).astype(str) + g["unit"] + ")",
            "공급처": g["supplier_name"],
            "도착 예정": g["arrival"].dt.strftime("%m-%d"),
            "단가": g["unit_price"].map("{:,.0f}원".format),
            "총액": g["total"].map("{:,.0f}원".format),
            "L+R일 소모": g["demand_lr"].round(0).astype(int),
            "입고 예정": g["incoming_total"].round(0).astype(int),
            "배송": g["lead_time_days"].astype(int).astype(str) + "일",
            "검토기준/목표": g["reorder_point"].round(0).astype(int).astype(str) + " / " + g["target_qty"].round(0).astype(int).astype(str),
            "지연": g["delayed"].map({True: "⚠️ 도착 지연", False: ""}),
        })
        print(f"\n[{stores[s]}] {len(g)}개 품목 · 합계 {g['total'].sum():,.0f}원 (배송비 제외)")
        print(t.to_string(index=False))
    print(f"\n발주 대상 아님(재고가 검토 기준보다 많음): {(~res['trigger']).sum()}개 품목")
    if len(excluded):
        print("\n[추천에서 뺀 품목]")
        print(excluded.to_string(index=False))
    else:
        print("추천에서 뺀 품목(재고 미설정 등): 없음")
    if len(rec):
        print("\n[근거 JSON 예 (policy_basis 모양)]")
        print(rec.iloc[0]["basis"])


if __name__ == "__main__":
    main()
