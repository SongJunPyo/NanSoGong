-- 이미 저장된 토스 주문의 주문 전체 할인(난소공 쿠폰 등)을 판매 항목에 나눠 넣는다 (#449).
-- 매출 합계는 sales_order_item.amount 만 더해서, 주문 전체 할인이 있으면 할인만큼 매출이 크게 잡혔다.
-- 새로 받는 주문은 PosOrderClient.spreadOrderDiscount 가 같은 방식으로 나눈다. 재수신은 항목 금액을 고치지 않아 여기서 한 번 맞춘다.
--
-- 대상: 토스 연동에서 받은 완료 주문(원본 orderState = COMPLETED) 중 항목 금액 합 > 주문 결제액(total_amount)인 것.
--       금액이 모두 원 단위일 때만 고친다. 시연용 합성 판매는 원본에 orderState 가 없어 대상이 아니다.
-- 방식: 차이를 항목 금액 비율로 나누고(원 단위 버림), 남은 원은 나머지가 큰 항목부터(같으면 line_no 순) 1원씩 더한다.
WITH target AS (
    SELECT so.sales_order_id,
           SUM(soi.amount) AS line_sum,
           SUM(soi.amount) - so.total_amount AS gap
    FROM sales_order so
    JOIN integration i ON i.integration_id = so.integration_id AND i.provider = 'TOSS_PLACE'
    JOIN sales_order_item soi ON soi.sales_order_id = so.sales_order_id
    WHERE so.raw_payload ->> 'orderState' = 'COMPLETED'
      AND so.raw_payload ? 'chargePrice'
      AND so.total_amount >= 0
      AND so.total_amount = trunc(so.total_amount)
    GROUP BY so.sales_order_id, so.total_amount
    HAVING SUM(soi.amount) > so.total_amount
       AND bool_and(soi.amount = trunc(soi.amount))
), exact AS (
    SELECT soi.sales_order_item_id, soi.sales_order_id, soi.line_no, t.gap,
           t.gap * soi.amount / t.line_sum AS share
    FROM target t
    JOIN sales_order_item soi ON soi.sales_order_id = t.sales_order_id
), ranked AS (
    SELECT sales_order_item_id,
           floor(share) AS base,
           ROW_NUMBER() OVER (PARTITION BY sales_order_id ORDER BY share - floor(share) DESC, line_no) AS rn,
           gap - SUM(floor(share)) OVER (PARTITION BY sales_order_id) AS leftover
    FROM exact
), alloc AS (
    SELECT sales_order_item_id, base + CASE WHEN rn <= leftover THEN 1 ELSE 0 END AS add_discount
    FROM ranked
)
UPDATE sales_order_item soi
SET discount_amount = soi.discount_amount + a.add_discount,
    amount = soi.amount - a.add_discount,
    updated_at = now()
FROM alloc a
WHERE soi.sales_order_item_id = a.sales_order_item_id
  AND a.add_discount > 0;
