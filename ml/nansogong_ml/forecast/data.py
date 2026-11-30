"""1단계 데이터 준비: 매장 × 기본 메뉴 × 영업일 순판매 수량

    python -m nansogong_ml.forecast.data      (bash ml/run.sh data)

- 순판매 = quantity − canceled_quantity (설계 v1.1 의 refunded_qty 가 실제 표에서는 canceled_quantity)
- 취소(CANCELED) · 환불(REFUNDED) 주문, menu_id 없는 줄(POS 미연결), 옵션(menu_type = 'OPTION') 은 뺀다
- 판매가 없는 날은 0 으로 채운다. 메뉴별 첫 판매일 이전은 채우지 않는다
- 휴무일(정기 휴무 store.closed_days · 임시휴무 schedule TEMP_CLOSURE)은 is_closed 로 표시 → 학습에서 뺀다
"""
from datetime import date, datetime, timedelta
from zoneinfo import ZoneInfo

import pandas as pd

from nansogong_ml.db import read_sql

KST = ZoneInfo("Asia/Seoul")
WEEKDAY = {"mon": 0, "tue": 1, "wed": 2, "thu": 3, "fri": 4, "sat": 5, "sun": 6}

SALES_SQL = """
SELECT o.store_id, i.menu_id, o.business_date AS sales_date,
       SUM(i.quantity - i.canceled_quantity) AS qty
FROM sales_order o
JOIN sales_order_item i ON i.sales_order_id = o.sales_order_id AND i.store_id = o.store_id
JOIN menu m ON m.menu_id = i.menu_id AND m.store_id = o.store_id
WHERE o.status NOT IN ('CANCELED', 'REFUNDED')
  AND i.menu_id IS NOT NULL
  AND m.menu_type = 'MENU'
  AND o.business_date < :today            -- 오늘은 아직 영업 중일 수 있어서 뺀다
GROUP BY o.store_id, i.menu_id, o.business_date
"""

MENU_SQL = """
SELECT menu_id, store_id, name, category, price::float AS price, sale_status
FROM menu WHERE menu_type = 'MENU'
"""

STORE_SQL = "SELECT store_id, name, closed_days FROM store"

# 숨긴 일정(is_hidden = true)은 뺀다. end_at 은 '미포함'이라 1마이크로초 빼서 마지막 날(포함)을 구한다
SCHEDULE_SQL = """
SELECT schedule_id, store_id, schedule_type, expected_impact,
       (start_at AT TIME ZONE 'Asia/Seoul')::date AS first_date,
       ((end_at AT TIME ZONE 'Asia/Seoul') - interval '1 microsecond')::date AS last_date
FROM schedule
WHERE is_hidden = false
"""


def today_kst() -> date:
    return datetime.now(KST).date()


def load_raw(today: date | None = None) -> dict[str, pd.DataFrame]:
    """DB 에서 읽기만 한다 (쓰지 않는다)"""
    today = today or today_kst()
    sales = read_sql(SALES_SQL, today=today)
    sales["sales_date"] = pd.to_datetime(sales["sales_date"])
    sales["qty"] = sales["qty"].astype(int)
    return {
        "sales": sales,
        "menus": read_sql(MENU_SQL),
        "stores": read_sql(STORE_SQL),
        "schedules": read_sql(SCHEDULE_SQL),
    }


def schedule_days(schedules: pd.DataFrame) -> pd.DataFrame:
    """일정 한 건(기간)을 하루 한 줄로 편다 → store_id, date, schedule_type, expected_impact, schedule_id"""
    rows = []
    for s in schedules.itertuples():
        d = s.first_date
        while d <= s.last_date:
            rows.append((s.store_id, pd.Timestamp(d), s.schedule_type, s.expected_impact, s.schedule_id))
            d += timedelta(days=1)
    return pd.DataFrame(rows, columns=["store_id", "date", "schedule_type", "expected_impact", "schedule_id"])


def closed_reason(frame: pd.DataFrame, stores: pd.DataFrame, sched_days: pd.DataFrame) -> pd.Series:
    """각 줄(store_id, date)의 휴무 사유. 영업일이면 None. 임시휴무가 정기 휴무보다 먼저"""
    weekly = {
        r.store_id: {WEEKDAY[d] for d in (r.closed_days or []) if d in WEEKDAY}
        for r in stores.itertuples()
    }
    temp = set(
        sched_days.loc[sched_days["schedule_type"] == "TEMP_CLOSURE", ["store_id", "date"]]
        .itertuples(index=False, name=None)
    )
    reasons = []
    for store_id, d in zip(frame["store_id"], frame["date"]):
        if (store_id, d) in temp:
            reasons.append("임시 휴무")
        elif d.weekday() in weekly.get(store_id, set()):
            reasons.append("정기 휴무")
        else:
            reasons.append(None)
    return pd.Series(reasons, index=frame.index, dtype="object")


def build_daily(raw: dict[str, pd.DataFrame]) -> pd.DataFrame:
    """매장 × 메뉴 × 날짜 표. 메뉴 첫 판매일 ~ 그 매장 데이터 마지막 날까지 빠진 날을 0 으로 채운다

    반환 칸: store_id, menu_id, date, qty, closed_reason (휴무일이면 사유, 아니면 None)
    """
    sales = raw["sales"]
    cutoff = sales.groupby("store_id")["sales_date"].max()           # 매장별 데이터 마지막 날
    first = sales.groupby(["store_id", "menu_id"])["sales_date"].min()  # 메뉴별 첫 판매일

    grids = [
        pd.DataFrame({"store_id": s, "menu_id": m, "date": pd.date_range(start, cutoff[s], freq="D")})
        for (s, m), start in first.items()
    ]
    daily = pd.concat(grids, ignore_index=True)
    daily = daily.merge(
        sales.rename(columns={"sales_date": "date"}), on=["store_id", "menu_id", "date"], how="left"
    )
    daily["qty"] = daily["qty"].fillna(0).astype(int)
    daily["closed_reason"] = closed_reason(daily, raw["stores"], schedule_days(raw["schedules"]))
    return daily.sort_values(["store_id", "menu_id", "date"], ignore_index=True)


def main():
    raw = load_raw()
    daily = build_daily(raw)
    menus = raw["menus"].set_index("menu_id")
    stores = raw["stores"].set_index("store_id")

    print("=== 1단계 데이터 준비 ===")
    print(f"집계 줄 수(판매 있는 날): {len(raw['sales']):,} → 0 채운 뒤: {len(daily):,}")
    print(f"판매 0인 날 비율: {(daily['qty'] == 0).mean():.1%}")
    print(f"휴무일 줄 수(학습 제외): {daily['closed_reason'].notna().sum():,} "
          f"{daily['closed_reason'].value_counts().to_dict()}")
    print(f"정기 휴무 설정: {stores['closed_days'].to_dict()}")
    print("일정(숨김 제외):", raw["schedules"]["schedule_type"].value_counts().to_dict())

    print("\n[매장별]")
    by_store = daily.groupby("store_id").agg(
        메뉴수=("menu_id", "nunique"), 시작=("date", "min"), 끝=("date", "max"), 하루평균판매=("qty", "sum")
    )
    by_store["하루평균판매"] = (by_store["하루평균판매"] / daily.groupby("store_id")["date"].nunique()).round(1)
    by_store.insert(0, "매장", stores["name"])
    print(by_store.to_string())

    print("\n[메뉴별 하루 평균 판매 · 0인 날 비율]")
    by_menu = daily.groupby(["store_id", "menu_id"]).agg(
        평균=("qty", "mean"), 최대=("qty", "max"), 영인날=("qty", lambda q: (q == 0).mean())
    )
    by_menu.insert(0, "메뉴", [menus.loc[m, "name"] for _, m in by_menu.index])
    by_menu.insert(1, "분류", [menus.loc[m, "category"] for _, m in by_menu.index])
    by_menu["평균"] = by_menu["평균"].round(1)
    by_menu["영인날"] = by_menu["영인날"].map("{:.0%}".format)
    print(by_menu.to_string())

    no_sales = sorted(set(menus.index) - set(daily["menu_id"]))
    if no_sales:
        print(f"\n판매 기록이 없는 기본 메뉴(예측 대상 아님): {[menus.loc[m, 'name'] for m in no_sales]}")


if __name__ == "__main__":
    main()
