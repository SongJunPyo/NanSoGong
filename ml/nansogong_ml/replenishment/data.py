"""DB 에서 읽기만 하는 쿼리 모음 (쓰지 않는다)

시각 기준: 한국 시간. as_of = '이 시각까지의 기록으로 계산' (보통 데이터 마지막 날 다음 날 00:00)
"""
from datetime import date

import pandas as pd

from nansogong_ml.db import read_sql
from nansogong_ml.replenishment.config import CLOSED_LINE_STATUSES, FINISHED_PO_STATUSES

KST = "Asia/Seoul"


def as_of_ts(d: date) -> pd.Timestamp:
    """그 날 00:00 (한국 시간)"""
    return pd.Timestamp(d).tz_localize(KST)


def load_recipes() -> pd.DataFrame:
    """레시피 줄 + 메뉴 종류. 옵션 줄은 parent_menu_id(소속 기본 메뉴)가 있다"""
    df = read_sql("""
        SELECT r.store_id, r.menu_id, m.name AS menu_name, m.menu_type, m.parent_menu_id,
               r.item_id, r.quantity::float AS quantity, r.applies_to, r.valid_from, r.valid_to
        FROM recipe_item r JOIN menu m ON m.menu_id = r.menu_id AND m.store_id = r.store_id
    """)
    for c in ("valid_from", "valid_to"):
        df[c] = pd.to_datetime(df[c], utc=True).dt.tz_convert(KST)
    return df


def load_option_rates(start: date, end: date) -> pd.DataFrame:
    """기본 메뉴 1개당 옵션별 평균 선택 수량 (start ≤ 영업일 < end, 취소 · 환불 주문 제외, 순판매 기준)

    options JSON: [{code, name, qty, price, menuId}] — qty 는 메뉴 1개당 수량
    → rate = Σ(옵션 qty × 순판매 수량) ÷ Σ 순판매 수량
    """
    return read_sql("""
        WITH line AS (
          SELECT i.menu_id, i.quantity - i.canceled_quantity AS net, i.options
          FROM sales_order_item i JOIN sales_order o ON o.sales_order_id = i.sales_order_id AND o.store_id = i.store_id
          WHERE o.status NOT IN ('CANCELED', 'REFUNDED') AND i.menu_id IS NOT NULL
            AND o.business_date >= :start AND o.business_date < :end
        ), base AS (SELECT menu_id, SUM(net) AS net FROM line GROUP BY menu_id),
        opt AS (
          SELECT l.menu_id, (e ->> 'menuId')::bigint AS option_menu_id, SUM((e ->> 'qty')::numeric * l.net) AS qty
          FROM line l CROSS JOIN LATERAL jsonb_array_elements(l.options) e
          WHERE e ->> 'menuId' IS NOT NULL
          GROUP BY 1, 2
        )
        SELECT opt.menu_id, opt.option_menu_id, (opt.qty / NULLIF(base.net, 0))::float AS rate
        FROM opt JOIN base USING (menu_id)
    """, start=start, end=end)


def load_order_type_shares(start: date, end: date) -> pd.DataFrame:
    """메뉴별 매장(DINE_IN) 비율. 포장 · 배달 = 1 − 매장 비율. UNKNOWN 주문은 비율 계산에서 뺀다

    메뉴에 알려진 주문이 없으면 같은 매장 전체 비율을 쓴다 (store_share)
    """
    return read_sql("""
        WITH line AS (
          SELECT o.store_id, i.menu_id, o.order_type, i.quantity - i.canceled_quantity AS net
          FROM sales_order_item i JOIN sales_order o ON o.sales_order_id = i.sales_order_id AND o.store_id = i.store_id
          WHERE o.status NOT IN ('CANCELED', 'REFUNDED') AND i.menu_id IS NOT NULL AND o.order_type <> 'UNKNOWN'
            AND o.business_date >= :start AND o.business_date < :end
        ), menu_share AS (
          SELECT store_id, menu_id, (SUM(net) FILTER (WHERE order_type = 'DINE_IN'))::float / NULLIF(SUM(net), 0) AS dine_share
          FROM line GROUP BY 1, 2
        ), store_share AS (
          SELECT store_id, (SUM(net) FILTER (WHERE order_type = 'DINE_IN'))::float / NULLIF(SUM(net), 0) AS store_share
          FROM line GROUP BY 1
        )
        SELECT m.store_id, m.menu_id, COALESCE(m.dine_share, s.store_share) AS dine_share
        FROM menu_share m JOIN store_share s USING (store_id)
    """, start=start, end=end)


def load_items() -> pd.DataFrame:
    """품목 + 주 공급처 + 최근 발주 단가(구매 단위 1개 가격). 데모에 이미 있는 reorder_point · target_qty 도 함께 (비교용)"""
    return read_sql("""
        SELECT i.item_id, i.store_id, i.name, i.unit, i.purchase_unit, i.pack_size::float AS pack_size,
               i.unit_cost::float AS unit_cost, i.is_active, i.default_supplier_id,
               s.name AS supplier_name, s.lead_time_days, s.order_channel,
               i.reorder_point::float AS db_reorder_point, i.target_qty::float AS db_target_qty, i.policy_basis AS db_policy_basis,
               p.unit_price::float AS last_unit_price
        FROM item i
        LEFT JOIN supplier s ON s.supplier_id = i.default_supplier_id
        LEFT JOIN LATERAL (
          SELECT pi.unit_price FROM purchase_order_item pi JOIN purchase_order o ON o.purchase_order_id = pi.purchase_order_id
          WHERE pi.item_id = i.item_id AND o.status <> 'CANCELED'
          ORDER BY o.ordered_at DESC NULLS LAST, pi.purchase_order_item_id DESC LIMIT 1
        ) p ON TRUE
        ORDER BY i.store_id, i.item_id
    """)


def load_stock(as_of: pd.Timestamp) -> pd.DataFrame:
    """추정 재고 (docs/rules/domain.md 재고 1~5)

    = as_of 이하 가장 최근 기준점(stock_count) 수량 + 기준 시각 초과 ~ as_of 이하에 발생(occurred_at)한 장부 변동 합
    기준점이 없으면 stock = NULL ('미설정'). 음수여도 그대로 둔다
    """
    return read_sql("""
        WITH base AS (
          SELECT DISTINCT ON (item_id) item_id, count_type, counted_qty, counted_at
          FROM stock_count WHERE counted_at <= :as_of
          ORDER BY item_id, counted_at DESC
        ), delta AS (
          SELECT t.item_id, SUM(t.qty_delta) AS qty
          FROM inventory_transaction t JOIN base b ON b.item_id = t.item_id
          WHERE t.occurred_at > b.counted_at AND t.occurred_at <= :as_of
          GROUP BY t.item_id
        )
        SELECT i.item_id, b.count_type AS base_type, b.counted_at AS base_at,
               (b.counted_qty + COALESCE(d.qty, 0))::float AS stock
        FROM item i LEFT JOIN base b ON b.item_id = i.item_id LEFT JOIN delta d ON d.item_id = i.item_id
    """, as_of=as_of.to_pydatetime())


def load_incoming() -> pd.DataFrame:
    """끝나지 않은 발주(RECEIVED · CLOSED · CANCELED 가 아닌 것)의 줄별 남은 수량 (관리 단위)

    남은 수량 = (주문 수량 − 정상 입고 수량 합) × units_per_order  (둘 다 구매 단위, 0 미만이면 0)
    줄 상태가 RECEIVED · REJECTED · CLOSED_REMAINING 이면 더 올 것이 없어서 0 (파손 · 오배송분이 '올 것'으로 남지 않게)
    """
    df = read_sql(f"""
        SELECT o.purchase_order_id, o.store_id, o.status, o.expected_arrival,
               pi.purchase_order_item_id, pi.item_id, pi.line_status,
               pi.quantity::float AS quantity, pi.units_per_order::float AS units_per_order,
               COALESCE(SUM(r.normal_qty), 0)::float AS normal_qty
        FROM purchase_order o
        JOIN purchase_order_item pi ON pi.purchase_order_id = o.purchase_order_id
        LEFT JOIN receipt_item r ON r.purchase_order_item_id = pi.purchase_order_item_id
        WHERE o.status NOT IN {FINISHED_PO_STATUSES}
        GROUP BY o.purchase_order_id, pi.purchase_order_item_id
    """)
    df["remaining"] = remaining_qty(df)
    df["expected_arrival"] = pd.to_datetime(df["expected_arrival"])
    return df


def remaining_qty(lines: pd.DataFrame) -> pd.Series:
    """발주 줄의 남은 수량 (관리 단위) = max(주문 수량 − 정상 입고, 0) × units_per_order. 끝난 줄 상태면 0"""
    open_line = ~lines["line_status"].isin(CLOSED_LINE_STATUSES)
    return ((lines["quantity"] - lines["normal_qty"]).clip(lower=0) * lines["units_per_order"]).where(open_line, 0.0)


def load_daily_ledger(start: date, end: date) -> pd.DataFrame:
    """품목 × 날짜(한국 시간)별 장부 변동 합 (start ≤ 날짜 < end). 시뮬레이션의 '실제 소모량'"""
    df = read_sql("""
        SELECT item_id, (occurred_at AT TIME ZONE 'Asia/Seoul')::date AS date, txn_type, SUM(qty_delta)::float AS qty
        FROM inventory_transaction
        WHERE occurred_at >= (:start)::date AT TIME ZONE 'Asia/Seoul' AND occurred_at < (:end)::date AT TIME ZONE 'Asia/Seoul'
        GROUP BY 1, 2, 3
    """, start=start, end=end)
    df["date"] = pd.to_datetime(df["date"])
    return df
