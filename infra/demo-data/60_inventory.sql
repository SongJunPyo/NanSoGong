-- 📦 재고: 판매 차감(SALE) · 취소 환원(CANCEL) → 매주 발주 · 입고(RECEIPT) · 폐기(DISPOSAL) · 13주마다 실사
--   사용량 = Σ(기본 레시피 + 옵션 레시피 × qty) × quantity (계약 규칙 6). 취소는 CANCEL 행 추가 (규칙 8)
--   중복 방지 키: SALE:{salesOrderItemId} · CANCEL:{salesOrderItemId}:{누적취소수량} (규칙 9, item_id 와 묶어서 UQ)
--   발주량 = 그 주 사용량 × 1.4 − 현재 재고 (구매 단위로 올림) → 3년 동안 음수 · 무한 증가 없이 유지
--   재고 = 마지막 실사 counted_qty + 그 뒤 변동 합. 실사 estimated_qty 는 정확히 이 값
--   발주 결제(payment_status)는 PENDING 으로 넣고 70_bank_expense 가 대금 출금과 맞춰 PAID 로 바꾼다
SET TIME ZONE 'Asia/Seoul';
SELECT setseed(0.20261125);
-- 시연 기준 시각 (load.sh 의 DEMO_STOCK_AT). A 의 부족 5개 · 남는 재료는 이 시각의 재고로 맞춘다. 기본은 적재 시각
--   미래 판매를 미리 만들면(DEMO_SALES_THROUGH) 적재 뒤 ~ 이 시각 사이 판매만큼 실사 수량을 더 잡는다 (8)
\if :{?demo_stock_at}
\else
SELECT now()::text AS demo_stock_at \gset
\endif

CREATE TEMP TABLE demo_s AS
SELECT v.code, s.store_id FROM (VALUES ('A', 'demo-office'), ('A', 'demo-office2'), ('A', 'demo-office3'), ('A', 'demo-office4'), ('A', 'demo-office5')) AS v(code, login_id)
JOIN member m ON m.login_id = v.login_id JOIN store s ON s.member_id = m.member_id;

CREATE TEMP TABLE demo_cost_period AS
SELECT ic.item_id, ic.unit_cost, ic.effective_from AS valid_from,
       COALESCE(lead(ic.effective_from) OVER (PARTITION BY ic.item_id ORDER BY ic.effective_from), 'infinity'::timestamptz) AS valid_to
FROM item_cost ic WHERE ic.store_id IN (SELECT store_id FROM demo_s);

-- 1) 판매 차감 (판매 항목 × 재료 1행)
INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, unit_cost, sales_order_item_id, receipt_item_id,
                                   reversed_inventory_transaction_id, occurred_at, recorded_at, idempotency_key, memo, created_at)
SELECT u.store_id, u.item_id, 'SALE', -u.qty, cp.unit_cost, u.sales_order_item_id, NULL, NULL,
       u.ordered_at, u.ordered_at + interval '5 minutes', 'SALE:' || u.sales_order_item_id, NULL, u.ordered_at + interval '5 minutes'
FROM (
  SELECT x.store_id, x.sales_order_item_id, x.ordered_at, r.item_id, sum(x.quantity * x.per_item * r.quantity) AS qty
  FROM (
    SELECT i.store_id, i.sales_order_item_id, i.quantity, 1::numeric AS per_item, so.ordered_at, so.order_type, i.menu_id AS recipe_menu_id
    FROM sales_order_item i JOIN sales_order so ON so.sales_order_id = i.sales_order_id
    WHERE i.store_id IN (SELECT store_id FROM demo_s) AND i.deduct_status = 'DONE'
    UNION ALL
    SELECT i.store_id, i.sales_order_item_id, i.quantity, (opt ->> 'qty')::numeric, so.ordered_at, so.order_type, (opt ->> 'menuId')::bigint
    FROM sales_order_item i JOIN sales_order so ON so.sales_order_id = i.sales_order_id
    CROSS JOIN LATERAL jsonb_array_elements(i.options) AS opt
    WHERE i.store_id IN (SELECT store_id FROM demo_s) AND i.deduct_status = 'DONE' AND opt ->> 'menuId' IS NOT NULL
  ) AS x
  JOIN recipe_item r
    ON r.menu_id = x.recipe_menu_id
   AND x.ordered_at >= r.valid_from AND (r.valid_to IS NULL OR x.ordered_at < r.valid_to)
   AND (r.applies_to = 'ALL'
        OR (r.applies_to = 'TAKEOUT_DELIVERY' AND x.order_type IN ('TAKEOUT', 'DELIVERY'))
        OR (r.applies_to = 'DINE_IN'          AND x.order_type = 'DINE_IN'))
  GROUP BY 1, 2, 3, 4
) AS u
JOIN demo_cost_period cp ON cp.item_id = u.item_id AND u.ordered_at >= cp.valid_from AND u.ordered_at < cp.valid_to;

-- 2) 취소 환원 (원래 차감 단가 그대로)
INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, unit_cost, sales_order_item_id, receipt_item_id,
                                   reversed_inventory_transaction_id, occurred_at, recorded_at, idempotency_key, memo, created_at)
SELECT t.store_id, t.item_id, 'CANCEL', -t.qty_delta, t.unit_cost, t.sales_order_item_id, NULL, t.inventory_transaction_id,
       so.canceled_at, so.canceled_at + interval '5 minutes',
       'CANCEL:' || i.sales_order_item_id || ':' || i.canceled_quantity, '주문 취소', so.canceled_at + interval '5 minutes'
FROM inventory_transaction t
JOIN sales_order_item i ON i.sales_order_item_id = t.sales_order_item_id
JOIN sales_order so     ON so.sales_order_id = i.sales_order_id
WHERE t.txn_type = 'SALE' AND i.canceled_quantity > 0 AND t.store_id IN (SELECT store_id FROM demo_s);

-- 3) 주 단위 계획 (월요일 시작)
CREATE TEMP TABLE demo_param AS
SELECT (current_date - 1095) - (extract(isodow FROM current_date - 1095)::int - 1) AS d0;

CREATE TEMP TABLE demo_week AS
SELECT w AS week_no, (SELECT d0 FROM demo_param) + 7 * w AS week_start
FROM generate_series(0, (current_date - (SELECT d0 FROM demo_param)) / 7) AS w;

CREATE TEMP TABLE demo_cons AS
WITH c AS (
  SELECT t.item_id, (t.occurred_at::date - (SELECT d0 FROM demo_param)) / 7 AS week_no, -sum(t.qty_delta) AS cons
  FROM inventory_transaction t
  WHERE t.txn_type IN ('SALE', 'CANCEL') AND t.store_id IN (SELECT store_id FROM demo_s)
  GROUP BY 1, 2
)
SELECT it.item_id, it.store_id, it.default_supplier_id AS supplier_id, it.pack_size,
       it.category IN ('유제품', '신선', '베이커리', '디저트완제품', '육가공') AS perishable,
       w.week_no, w.week_start, COALESCE(c.cons, 0) AS cons,
       CASE WHEN it.category IN ('유제품', '신선', '베이커리', '디저트완제품', '육가공')
            THEN round(COALESCE(c.cons, 0) * 0.02) ELSE 0 END AS waste,          -- 신선 품목 2% 폐기
       (w.week_no > 0 AND w.week_no % 13 = 0) AS is_count,
       round((0.97 + 0.03 * ((hashtext(it.name || ':' || w.week_no) & 1048575) / 1048576.0))::numeric, 4) AS count_factor   -- 매장이 아니라 품목 · 주로 정한 난수 (데모 매장 5개가 같게)
FROM item it CROSS JOIN demo_week w
LEFT JOIN c ON c.item_id = it.item_id AND c.week_no = w.week_no
WHERE it.store_id IN (SELECT store_id FROM demo_s);

CREATE TEMP TABLE demo_init AS           -- 초기 재고 = 처음 4주 평균 사용량 × 1.5
SELECT item_id, greatest(ceil(avg(cons) * 1.5), max(pack_size)) AS init_stock
FROM demo_cons WHERE week_no BETWEEN 1 AND 4 GROUP BY 1;

CREATE TEMP TABLE demo_plan AS
WITH RECURSIVE r(item_id, week_no, stock_start) AS (
  SELECT i.item_id, 0, i.init_stock::numeric FROM demo_init i
  UNION ALL
  SELECT r.item_id, r.week_no + 1,
         (CASE WHEN c.is_count THEN round(r.stock_start * c.count_factor) ELSE r.stock_start END)
         + greatest(0, ceil((c.cons * 1.4 - (CASE WHEN c.is_count THEN round(r.stock_start * c.count_factor) ELSE r.stock_start END)) / c.pack_size)) * c.pack_size
         - c.cons - c.waste
  FROM r JOIN demo_cons c ON c.item_id = r.item_id AND c.week_no = r.week_no
  WHERE r.week_no < (SELECT max(week_no) FROM demo_week)
)
SELECT c.*, r.stock_start, x.after_count,
       greatest(0, ceil((c.cons * 1.4 - x.after_count) / c.pack_size))::int AS packs
FROM r JOIN demo_cons c ON c.item_id = r.item_id AND c.week_no = r.week_no
CROSS JOIN LATERAL (SELECT CASE WHEN c.is_count THEN round(r.stock_start * c.count_factor) ELSE r.stock_start END AS after_count) AS x;

-- 4) 실사 (초기 + 13주마다, 월요일 06:00)
INSERT INTO stock_count (store_id, item_id, count_type, estimated_qty, counted_qty, counted_at, memo, created_at)
SELECT store_id, item_id, 'INITIAL', NULL, stock_start, week_start + time '06:00', '재고 계산 시작', week_start + time '06:00'
FROM demo_plan WHERE week_no = 0
UNION ALL
SELECT store_id, item_id, 'COUNT', stock_start, after_count, week_start + time '06:00',
       CASE WHEN after_count < stock_start THEN '실사 차이 (손실 · 계량 오차)' END, week_start + time '06:00'
FROM demo_plan WHERE is_count;

-- 5) 발주: 매주 월 07:00 주문 → 화 10:00 도착 (아직 안 온 이번 주 발주는 SHIPPING)
CREATE TEMP TABLE demo_po_line AS
SELECT p.store_id, p.supplier_id, p.week_start,
       'po-' || p.store_id || '-' || p.supplier_id || '-' || to_char(p.week_start, 'YYYYMMDD') AS workflow_key,
       (p.week_start + time '07:00')::timestamptz AS ordered_at,
       ((p.week_start + 1) + time '10:00')::timestamptz AS arrive_at,
       p.item_id, p.packs, p.pack_size, p.perishable, it.name, it.purchase_unit,
       round(cp.unit_cost * p.pack_size, 2) AS unit_price
FROM demo_plan p
JOIN item it ON it.item_id = p.item_id
JOIN demo_cost_period cp ON cp.item_id = p.item_id
 AND (p.week_start + time '07:00')::timestamptz >= cp.valid_from AND (p.week_start + time '07:00')::timestamptz < cp.valid_to
WHERE p.packs > 0;

INSERT INTO purchase_order (store_id, supplier_id, order_method, status, subtotal, shipping_fee, total_amount,
                            payment_status, paid_amount, paid_at,
                            ordered_at, expected_arrival, external_order_ref, approval_id, workflow_key, created_at, updated_at)
SELECT l.store_id, l.supplier_id, 'MANUAL',                         -- 최근 8주 API 거래처는 80_agent 가 API 로
       CASE WHEN l.arrive_at < now() THEN 'RECEIVED' ELSE 'SHIPPING' END,
       s.subtotal, CASE WHEN s.subtotal >= 50000 THEN 0 ELSE 3000 END,
       s.subtotal + CASE WHEN s.subtotal >= 50000 THEN 0 ELSE 3000 END,
       'PENDING', NULL, NULL,
       l.ordered_at, l.arrive_at::date, NULL, NULL, l.workflow_key, l.ordered_at, now()
FROM (SELECT DISTINCT store_id, supplier_id, workflow_key, ordered_at, arrive_at FROM demo_po_line) AS l
JOIN (SELECT workflow_key, round(sum(packs * unit_price)) AS subtotal FROM demo_po_line GROUP BY 1) AS s
  ON s.workflow_key = l.workflow_key;

INSERT INTO purchase_order_item (store_id, purchase_order_id, item_id, quantity, units_per_order, unit_price, product_name, product_ref,
                                 product_options, purchase_unit, line_status, closed_at, close_reason, created_at, updated_at)
SELECT po.store_id, po.purchase_order_id, l.item_id, l.packs, l.pack_size, l.unit_price, l.name, 'SKU-' || l.item_id,
       NULL, l.purchase_unit,
       CASE WHEN l.arrive_at < now() THEN 'RECEIVED' ELSE 'ACCEPTED' END, NULL, NULL, l.ordered_at, now()
FROM demo_po_line l JOIN purchase_order po ON po.workflow_key = l.workflow_key;

INSERT INTO receipt_item (store_id, purchase_order_item_id, arrived_qty, arrived_at, expiry_date, normal_qty, damaged_qty, wrong_qty,
                          confirmed_at, idempotency_key, issue_note, created_at)
SELECT poi.store_id, poi.purchase_order_item_id, poi.quantity, l.arrive_at, CASE WHEN l.perishable THEN l.arrive_at::date + 7 END,
       poi.quantity, 0, 0, l.arrive_at + interval '20 minutes', 'RECEIPT:' || poi.purchase_order_item_id, NULL,
       l.arrive_at + interval '20 minutes'
FROM purchase_order_item poi
JOIN purchase_order po ON po.purchase_order_id = poi.purchase_order_id
JOIN demo_po_line l    ON l.workflow_key = po.workflow_key AND l.item_id = poi.item_id
WHERE l.arrive_at < now();

-- 파손 예시 1건: C 마카롱 가장 최근 입고 1박스 → 발주 NEEDS_CHECK
CREATE TEMP TABLE demo_damaged AS
SELECT ri.receipt_item_id, poi.purchase_order_id
FROM receipt_item ri
JOIN purchase_order_item poi ON poi.purchase_order_item_id = ri.purchase_order_item_id
JOIN item it ON it.item_id = poi.item_id
WHERE it.name = '마카롱' AND it.store_id IN (SELECT store_id FROM demo_s WHERE code = 'C')
ORDER BY ri.arrived_at DESC LIMIT 1;

UPDATE receipt_item SET normal_qty = arrived_qty - 1, damaged_qty = 1, issue_note = '상자 모서리 파손 1박스, 사진 보관'
WHERE receipt_item_id = (SELECT receipt_item_id FROM demo_damaged);
UPDATE purchase_order SET status = 'NEEDS_CHECK', updated_at = now()
WHERE purchase_order_id = (SELECT purchase_order_id FROM demo_damaged);

-- 6) 입고 · 폐기 장부
INSERT INTO inventory_transaction (store_id, item_id, txn_type, qty_delta, unit_cost, sales_order_item_id, receipt_item_id,
                                   reversed_inventory_transaction_id, occurred_at, recorded_at, idempotency_key, memo, created_at)
SELECT ri.store_id, poi.item_id, 'RECEIPT', ri.normal_qty * poi.units_per_order, round(poi.unit_price / poi.units_per_order, 4), NULL::bigint,
       ri.receipt_item_id, NULL::bigint, ri.arrived_at, ri.confirmed_at, 'RECEIPT:' || ri.receipt_item_id, NULL, ri.confirmed_at
FROM receipt_item ri
JOIN purchase_order_item poi ON poi.purchase_order_item_id = ri.purchase_order_item_id
WHERE ri.store_id IN (SELECT store_id FROM demo_s)
UNION ALL
SELECT c.store_id, c.item_id, 'DISPOSAL', -c.waste, cp.unit_cost, NULL, NULL, NULL,
       (c.week_start + 6) + time '23:30', (c.week_start + 6) + time '23:35',
       'DISPOSAL:' || c.item_id || ':' || c.week_start, '유통기한 경과', (c.week_start + 6) + time '23:35'
FROM demo_cons c
JOIN demo_cost_period cp ON cp.item_id = c.item_id
 AND ((c.week_start + 6) + time '23:30')::timestamptz >= cp.valid_from
 AND ((c.week_start + 6) + time '23:30')::timestamptz <  cp.valid_to
WHERE c.waste > 0 AND c.week_start + 6 < current_date;

-- 7) 품목별 발주 기준 (최근 28일 평균 사용량)
UPDATE item it
SET reorder_point = round(x.daily * (sp.lead_time_days + 1) * 1.2, 3),
    target_qty    = round(x.daily * 7 * 1.4, 3),
    policy_basis  = jsonb_build_object('basis', '최근 28일 평균 사용량', 'dailyUsage', round(x.daily, 3),
                                       'leadTimeDays', sp.lead_time_days, 'calculatedAt', now()::text, 'confirmedByOwner', true),
    updated_at = now()
FROM (SELECT t.item_id, -sum(t.qty_delta) / 28 AS daily FROM inventory_transaction t
      WHERE t.txn_type IN ('SALE', 'CANCEL') AND t.occurred_at >= current_date - 28 AND t.occurred_at <= now()
        AND t.store_id IN (SELECT store_id FROM demo_s) GROUP BY 1) AS x,
     supplier sp
WHERE it.item_id = x.item_id AND sp.supplier_id = it.default_supplier_id;

-- 8) A 시연 재고 (데모 매장 5개 각각): 적재 시각에 재고 조사(COUNT) 한 번 → 부족 5개 · 남는 재료 2개 · 나머지 충분
--   주간 계획만으로는 적재한 주의 발주가 어제까지 쓴 양으로만 잡혀 거의 모든 품목이 부족으로 보인다
--   부족 기준은 서버가 매일 다시 정한다 (InventoryReorderPointCalculator): 최근 90일 동안 n일(배송 기간 + 여유 1일) 실제 소모의 95% 분위수.
--   같은 방식으로 기준을 어림하고(rp) 그 배수로 실사 수량을 정한다
--     부족: 우유 ×0.2 (거의 바닥) · 식빵 ×0.35 · 컵뚜껑 ×0.4 · 바닐라시럽 ×0.45 · 계란 ×0.5
--           (우유 · 바닐라시럽 · 계란 = 쇼핑몰 발주, 식빵 · 컵뚜껑 = 다온베이커리포장 전화 주문)
--     남는 재료: 크림치즈 25일 · 콜드브루원액 20일 치 (단가 오르기 전에 많이 사 둠 → 신메뉴 추천 근거)
--     나머지: 기준 ×2.5
--   🚨 금요일 · 토요일에 적재하면 서버가 다음 날(주말) 예측으로 기준을 낮춰 배송 0일 품목(식빵 · 컵뚜껑)이 부족에서 빠질 수 있다
CREATE TEMP TABLE demo_a_target AS
WITH a AS (SELECT store_id FROM demo_s WHERE code = 'A'),
days AS (SELECT gs::date AS d FROM generate_series(current_date - 90, current_date - 1, interval '1 day') AS gs),
use AS (
  SELECT it.item_id, dd.d, COALESCE(-sum(t.qty_delta), 0) AS q
  FROM item it CROSS JOIN days dd
  LEFT JOIN inventory_transaction t
         ON t.item_id = it.item_id AND t.txn_type IN ('SALE', 'CANCEL')
        AND t.occurred_at >= dd.d AND t.occurred_at < dd.d + 1
  WHERE it.store_id IN (SELECT store_id FROM a)
  GROUP BY 1, 2
),
win AS (
  SELECT u.item_id, u.d, u.q, lead(u.q) OVER (PARTITION BY u.item_id ORDER BY u.d) AS q_next FROM use u
),
rp AS (
  SELECT it.item_id, it.name, it.unit, sp.lead_time_days + 1 AS n,
         percentile_cont(0.95) WITHIN GROUP (ORDER BY CASE WHEN sp.lead_time_days + 1 = 1 THEN w.q ELSE w.q + w.q_next END) AS rp,
         avg(w.q) AS daily
  FROM win w JOIN item it ON it.item_id = w.item_id JOIN supplier sp ON sp.supplier_id = it.default_supplier_id
  WHERE sp.lead_time_days + 1 = 1 OR w.q_next IS NOT NULL
  GROUP BY 1, 2, 3, 4
)
SELECT rp.item_id, rp.name, rp.n, rp.rp, rp.daily,
       CASE rp.name WHEN '우유' THEN 'SHORT' WHEN '식빵' THEN 'SHORT' WHEN '컵뚜껑' THEN 'SHORT'
                    WHEN '바닐라시럽' THEN 'SHORT' WHEN '계란' THEN 'SHORT'
                    WHEN '크림치즈' THEN 'SURPLUS' WHEN '콜드브루원액' THEN 'SURPLUS' ELSE 'ENOUGH' END AS kind,
       round(CASE rp.name WHEN '우유' THEN rp.rp * 0.2 WHEN '식빵' THEN rp.rp * 0.35 WHEN '컵뚜껑' THEN rp.rp * 0.4
                          WHEN '바닐라시럽' THEN rp.rp * 0.45 WHEN '계란' THEN rp.rp * 0.5
                          WHEN '크림치즈' THEN rp.daily * 25 WHEN '콜드브루원액' THEN rp.daily * 20
                          ELSE rp.rp * 2.5 END
             / CASE WHEN rp.unit = 'EA' THEN 1 ELSE 10 END) * CASE WHEN rp.unit = 'EA' THEN 1 ELSE 10 END AS qty
FROM rp;

-- 부족 품목은 아직 도착하지 않은 발주를 없앤다 (입고 예정이 있으면 발주 필요 목록 · 쿠폰 재고 확인에서 부족으로 보지 않는다)
DELETE FROM purchase_order_item poi
USING demo_a_target t
WHERE poi.item_id = t.item_id AND t.kind = 'SHORT' AND poi.line_status <> 'RECEIVED';
DELETE FROM purchase_order po
WHERE po.store_id IN (SELECT store_id FROM demo_s WHERE code = 'A')
  AND NOT EXISTS (SELECT 1 FROM purchase_order_item poi WHERE poi.purchase_order_id = po.purchase_order_id);
UPDATE purchase_order po
SET subtotal = x.subtotal, shipping_fee = CASE WHEN x.subtotal >= 50000 THEN 0 ELSE 3000 END,
    total_amount = x.subtotal + CASE WHEN x.subtotal >= 50000 THEN 0 ELSE 3000 END
FROM (SELECT purchase_order_id, round(sum(quantity * unit_price)) AS subtotal FROM purchase_order_item GROUP BY 1) AS x
WHERE po.purchase_order_id = x.purchase_order_id AND po.status = 'SHIPPING'
  AND po.store_id IN (SELECT store_id FROM demo_s WHERE code = 'A');

INSERT INTO stock_count (store_id, item_id, count_type, estimated_qty, counted_qty, counted_at, memo, created_at)
SELECT it.store_id, t.item_id, 'COUNT',
       lc.counted_qty + COALESCE((SELECT sum(x.qty_delta) FROM inventory_transaction x
                                  WHERE x.item_id = t.item_id AND x.occurred_at > lc.counted_at AND x.occurred_at <= now() - interval '5 minutes'), 0),
       t.qty - COALESCE((SELECT sum(x.qty_delta) FROM inventory_transaction x   -- 시연 기준 시각까지 미리 만든 판매만큼 더 (기본은 0)
                         WHERE x.item_id = t.item_id AND x.occurred_at > now() - interval '5 minutes'
                           AND x.occurred_at <= :'demo_stock_at'::timestamptz), 0),
       now() - interval '5 minutes', '시연 전 재고 조사', now() - interval '5 minutes'
FROM demo_a_target t JOIN item it ON it.item_id = t.item_id
CROSS JOIN LATERAL (SELECT sc.counted_qty, sc.counted_at FROM stock_count sc
                    WHERE sc.item_id = t.item_id ORDER BY sc.counted_at DESC LIMIT 1) AS lc;

-- 서버가 다시 정하기 전까지 화면이 같은 결과를 보이게 A 의 기준도 같은 어림값으로 맞춘다
UPDATE item it
SET reorder_point = round(t.rp::numeric, 3),
    policy_basis  = it.policy_basis || jsonb_build_object('basis', '최근 90일 ' || t.n || '일 소모의 95% 분위수', 'protectionDays', t.n),
    updated_at = now()
FROM demo_a_target t WHERE it.item_id = t.item_id;

ANALYZE inventory_transaction;
