"""재료 소모량 · 재고 운영 기준 · 발주 추천 계산 규칙 단위 테스트 (DB 없이) — bash ml/run.sh test"""
import numpy as np
import pandas as pd

from nansogong_ml.replenishment.consumption import item_consumption, usage_table
from nansogong_ml.replenishment.data import remaining_qty
from nansogong_ml.replenishment.policy import exclusion_reason, item_policy, recommend, unit_price
from nansogong_ml.replenishment.simulate import run_item
from nansogong_ml.replenishment.stock import incoming_by_item

KST = "Asia/Seoul"
T0 = pd.Timestamp("2026-01-01", tz=KST)


def recipe(menu_id, item_id, qty, applies_to="ALL", menu_type="MENU", name="m", valid_from=T0, valid_to=pd.NaT):
    return {"store_id": 1, "menu_id": menu_id, "menu_name": name, "menu_type": menu_type, "parent_menu_id": None,
            "item_id": item_id, "quantity": qty, "applies_to": applies_to, "valid_from": valid_from, "valid_to": valid_to}


def test_옵션은_평균_선택량만큼_포장재는_포장_배달_비율만큼():
    recipes = pd.DataFrame([
        recipe(8, 1, 18.0),                                     # 아메리카노: 원두 18g
        recipe(8, 2, 1.0, applies_to="TAKEOUT_DELIVERY"),       # 컵 1개 (포장 · 배달만)
        recipe(24, 1, 9.0, menu_type="OPTION", name="샷 추가"),  # 샷 추가: 원두 +9g
    ])
    rates = pd.DataFrame({"menu_id": [8], "option_menu_id": [24], "rate": [0.10]})  # 10% 가 샷 추가
    shares = pd.DataFrame({"store_id": [1], "menu_id": [8], "dine_share": [0.3]})   # 매장 30%
    u = usage_table(recipes, rates, shares).groupby("item_id")["per_unit"].sum()
    assert u[1] == 18.0 + 0.10 * 9.0
    assert np.isclose(u[2], 0.7)


def test_대상_날짜에_유효한_레시피만_쓴다():
    change = pd.Timestamp("2026-03-10", tz=KST)
    usage = pd.DataFrame([
        {"store_id": 1, "menu_id": 8, "item_id": 1, "per_unit": 18.0, "valid_from": T0, "valid_to": change, "source": "기본"},
        {"store_id": 1, "menu_id": 8, "item_id": 1, "per_unit": 20.0, "valid_from": change, "valid_to": pd.NaT, "source": "기본"},
    ])
    menu_qty = pd.DataFrame({"store_id": 1, "menu_id": 8, "date": pd.to_datetime(["2026-03-09", "2026-03-10"]),
                             "pred": [10.0, 10.0], "upper": [15.0, 15.0]})
    c = item_consumption(menu_qty, usage).set_index("date")
    assert c["pred"].tolist() == [180.0, 200.0]                 # 3-10 부터 새 레시피 (valid_to 는 미포함)
    assert c["upper_dev"].tolist() == [90.0, 100.0]


def test_끝난_발주_줄은_남은_수량_0():
    lines = pd.DataFrame({
        "line_status": ["ORDERED", "PARTIALLY_RECEIVED", "RECEIVED", "REJECTED", "CLOSED_REMAINING"],
        "quantity": [3.0, 3.0, 3.0, 3.0, 3.0], "normal_qty": [0.0, 1.0, 2.0, 0.0, 1.0], "units_per_order": [50.0] * 5,
    })
    assert remaining_qty(lines).tolist() == [150.0, 100.0, 0.0, 0.0, 0.0]  # 파손 1개가 남아도 RECEIVED 면 0


def test_배송_기간_안에_도착하는_입고만_따로_세고_지난_도착일은_지연():
    as_of = pd.Timestamp("2026-11-24")
    inc = pd.DataFrame({
        "item_id": [1, 1, 1], "remaining": [100.0, 50.0, 30.0],
        "expected_arrival": pd.to_datetime(["2026-11-20", "2026-11-25", "2026-11-30"]),
    })
    r = incoming_by_item(inc, as_of, pd.Series({1: 1})).loc[1]
    assert r["incoming_total"] == 180.0
    assert r["incoming_within_lead"] == 150.0                   # 11-20(지연) + 11-25 (≤ 오늘 + 1일)
    assert r["delayed"]


def test_여유_재고는_제곱합의_제곱근과_단순_합():
    daily = pd.DataFrame({"pred": [10.0] * 14, "upper_dev": [3.0] * 14})
    p = item_policy(daily, lead_days=1, review_days=7, extra_days=0)
    assert p["reorder_point"] == 13.0                           # 1일: 10 + 3
    assert np.isclose(p["safety_lr"], 3.0 * np.sqrt(8))         # 8일 RSS
    assert p["safety_lr_sum"] == 24.0                           # 8일 단순 합
    assert np.isclose(p["target_qty"], 80 + 3.0 * np.sqrt(8))
    assert item_policy(daily, 1, 7, extra_days=1)["reorder_point"] == 20 + 3.0 * np.sqrt(2)


def test_추천_수량은_검토_기준_이하일_때만_구매_단위로_올림():
    pol = {"reorder_point": 100.0, "target_qty": 500.0}
    item = pd.Series({"stock": 80.0, "incoming_total": 0.0, "incoming_within_lead": 0.0, "pack_size": 120.0})
    assert recommend(item, pol) == {"trigger": True, "need": 420.0, "order_qty": 4}   # 420 ÷ 120 = 3.5 → 4
    item_more = item.copy(); item_more["incoming_total"] = 30.0                      # 80 + 30 > 100 → 대상 아님
    assert recommend(item_more, pol)["order_qty"] == 0
    item_exact = item.copy(); item_exact["stock"] = 20.0
    assert recommend(item_exact, {"reorder_point": 100.0, "target_qty": 380.0})["order_qty"] == 3  # 360 ÷ 120 = 3 딱


def test_재고_미설정은_발주_추천에서_뺀다():
    base = {"is_active": True, "stock": 10.0, "default_supplier_id": 1, "lead_time_days": 1, "pack_size": 10.0}
    assert exclusion_reason(pd.Series(base)) is None
    assert exclusion_reason(pd.Series({**base, "stock": np.nan})).startswith("재고 미설정")
    assert exclusion_reason(pd.Series({**base, "lead_time_days": np.nan})) == "배송 기간 미설정"


def test_단가는_최근_발주_단가_없으면_원가_곱하기_구매단위():
    assert unit_price(pd.Series({"last_unit_price": 3000.0, "unit_cost": 2.0, "pack_size": 1000.0})) == (3000.0, "최근 발주 단가")
    assert unit_price(pd.Series({"last_unit_price": np.nan, "unit_cost": 2.0, "pack_size": 1000.0}))[0] == 2000.0


def test_시뮬레이션_품절과_도착():
    # 하루 10개씩 쓰고 재고 15개로 시작. 예측도 정확히 10, 여유 0. 배송 1일 · 매일 점검 · 구매 단위 10
    actual = np.full(5, 10.0)
    pred, dev = np.full((5, 14), 10.0), np.zeros((5, 14))
    a = run_item(actual, pred, dev, 15.0, lead=1, pack=10.0, price=1000.0, review_every=1, safety="rss", protect_extra=0)
    b = run_item(actual, pred, dev, 15.0, lead=1, pack=10.0, price=1000.0, review_every=1, safety="rss", protect_extra=1)
    assert a["품절일수"] > 0          # 요청 공식: 첫날 재고 15 > 기준 10 이라 안 시키고, 둘째 날 5개뿐이라 품절
    assert b["품절일수"] == 0         # 보완 공식: 첫날 15 ≤ 기준 20 → 시켜서 둘째 날 아침 도착
