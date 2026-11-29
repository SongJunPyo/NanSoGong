"""수요 예측 계산 규칙 단위 테스트 (DB 없이 가짜 표로) — bash ml/run.sh test"""
from datetime import date

import numpy as np
import pandas as pd

from nansogong_ml.forecast.data import build_daily, schedule_days
from nansogong_ml.forecast.features import add_features, check_no_leak
from nansogong_ml.forecast.predict import drivers_for, gap_for
from nansogong_ml.forecast.train import interval


def raw_of(sales, closed_days=None, schedules=()):
    return {
        "sales": pd.DataFrame(sales, columns=["store_id", "menu_id", "sales_date", "qty"]).assign(
            sales_date=lambda d: pd.to_datetime(d["sales_date"])),
        "menus": pd.DataFrame({"menu_id": [10, 11], "store_id": [1, 1], "name": ["a", "b"],
                               "category": ["커피", "디저트"], "price": [3000.0, 4000.0],
                               "sale_status": ["ON_SALE", "ON_SALE"]}),
        "stores": pd.DataFrame({"store_id": [1], "name": ["s"], "closed_days": [closed_days or []]}),
        "schedules": pd.DataFrame(list(schedules),
                                  columns=["schedule_id", "store_id", "schedule_type", "expected_impact", "first_date", "last_date"]),
    }


def test_빠진_날은_0_첫_판매일_이전은_채우지_않는다():
    raw = raw_of([(1, 10, "2026-11-01", 5), (1, 10, "2026-11-04", 2), (1, 11, "2026-11-03", 1)])
    daily = build_daily(raw)
    a = daily[daily["menu_id"] == 10]
    assert a["qty"].tolist() == [5, 0, 0, 2]                          # 11-01 ~ 11-04
    b = daily[daily["menu_id"] == 11]
    assert b["date"].min() == pd.Timestamp("2026-11-03")              # 첫 판매일부터
    assert b["date"].max() == pd.Timestamp("2026-11-04")              # 매장 마지막 날까지


def test_정기_휴무와_임시휴무는_휴무로_표시한다():
    # 2026-11-01 은 일요일
    raw = raw_of(
        [(1, 10, "2026-10-30", 3), (1, 10, "2026-11-04", 3)],
        closed_days=["sun"],
        schedules=[(7, 1, "TEMP_CLOSURE", None, date(2026, 11, 2), date(2026, 11, 3))],
    )
    daily = build_daily(raw).set_index("date")["closed_reason"]
    assert daily[pd.Timestamp("2026-11-01")] == "정기 휴무"
    assert daily[pd.Timestamp("2026-11-02")] == "임시 휴무"
    assert daily[pd.Timestamp("2026-11-03")] == "임시 휴무"
    assert daily[pd.Timestamp("2026-11-04")] is None


def test_일정은_첫날부터_마지막날까지_하루씩_펼친다():
    s = pd.DataFrame([(1, 1, "EXAM", "INCREASE", date(2026, 11, 10), date(2026, 11, 12))],
                     columns=["schedule_id", "store_id", "schedule_type", "expected_impact", "first_date", "last_date"])
    assert schedule_days(s)["date"].dt.day.tolist() == [10, 11, 12]


def test_휴무일_판매는_과거_평균에서_뺀다():
    sales = [(1, 10, f"2026-10-{d:02d}", 10) for d in range(1, 32)]
    raw = raw_of(sales, closed_days=["sun"])
    df = add_features(build_daily(raw), raw["menus"], raw["schedules"])
    # 휴무일(일요일)도 0 이 아니라 10 이 들어 있지만, 평균은 휴무일을 빼고 계산된다 → 그대로 10
    assert df["recent_mean"].dropna().eq(10).all()
    sunday_lag = df.loc[df["date"] == pd.Timestamp("2026-10-11"), "lag"].iloc[0]  # 7일 전 = 10-04 일요일
    assert np.isnan(sunday_lag)


def test_당일과_최근_6일_판매가_피처에_섞이지_않는다():
    rng = np.random.default_rng(1)
    sales = [(1, 10, d, int(rng.integers(0, 50))) for d in pd.date_range("2026-08-01", "2026-11-01")]
    raw = raw_of(sales, schedules=[(1, 1, "EXAM", "INCREASE", date(2026, 10, 1), date(2026, 10, 7))])
    for gap in (7, 14):  # 1~7일 앞 · 8~14일 앞 모델 모두
        assert check_no_leak(build_daily(raw), raw["menus"], raw["schedules"], pd.Timestamp("2026-10-20"), gap)


def test_8_14일_모델은_14일_전_판매부터_쓴다():
    sales = [(1, 10, d, i) for i, d in enumerate(pd.date_range("2026-09-01", "2026-10-31"))]
    raw = raw_of(sales)
    df = add_features(build_daily(raw), raw["menus"], raw["schedules"], gap=14).set_index("date")
    day = pd.Timestamp("2026-10-20")
    assert df.loc[day, "lag"] == df.loc[day - pd.Timedelta(14, unit="D"), "qty"]
    same_dow = [df.loc[day - pd.Timedelta(k, unit="D"), "qty"] for k in (14, 21, 28, 35)]
    assert df.loc[day, "same_dow_mean"] == np.mean(same_dow)


def test_며칠_앞이냐에_따라_모델을_고른다():
    assert [gap_for(k) for k in (1, 7, 8, 14)] == [7, 7, 14, 14]


def test_기타_일정은_예상_영향으로_나누고_모르면_넣지_않는다():
    sales = [(1, 10, f"2026-10-{d:02d}", 10) for d in range(1, 11)]
    raw = raw_of(sales, schedules=[
        (1, 1, "OTHER", "DECREASE", date(2026, 10, 2), date(2026, 10, 3)),
        (2, 1, "OTHER", "INCREASE", date(2026, 10, 5), date(2026, 10, 5)),
        (3, 1, "OTHER", "UNKNOWN", date(2026, 10, 7), date(2026, 10, 7)),
        (4, 1, "OTHER", None, date(2026, 10, 8), date(2026, 10, 8)),
    ])
    df = add_features(build_daily(raw), raw["menus"], raw["schedules"]).set_index("date")
    assert df["is_other_decrease"].loc["2026-10-01":"2026-10-04"].tolist() == [0, 1, 1, 0]
    assert df["is_other_increase"].loc["2026-10-05"] == 1
    assert df.loc["2026-10-07":"2026-10-08", ["is_other_increase", "is_other_decrease"]].to_numpy().sum() == 0


def test_구간은_0_이상이고_예측값을_감싼다():
    lo, hi = interval(np.array([-1.0, 5.0, 3.0]), np.array([4.0, 2.0, 9.0]), np.array([2.0, 3.0, 10.0]))
    assert lo.tolist() == [0.0, 2.0, 3.0]
    assert hi.tolist() == [4.0, 5.0, 10.0]


def test_휴무일_drivers는_사유만():
    row = pd.Series({"closed_reason": "정기 휴무"})
    assert drivers_for(row, None, [], "2026-11-23") == {"closed": "정기 휴무", "scheduleIds": [], "dataUntil": "2026-11-23"}
