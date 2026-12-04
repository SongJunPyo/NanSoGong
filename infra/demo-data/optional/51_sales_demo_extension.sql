-- 세 데모 매장의 2026-12-03~12-31 판매·결제·환불·판매 유형을 보충한다.
-- 전체 load.sh/00_reset.sql을 실행하지 않는다. 기존 금액·결제·재고 장부와 수집 완료일은 변경하지 않는다.
-- 50_sales.sql은 이미 생성된 날짜를 건너뛰고 이번 배치의 주문에만 결제 행을 만든다.
-- 미래 행은 raw_payload.demo=true인 시연 자료이며 매출 조회는 서버 현재 시각 이후의 주문/취소를 제외한다.
-- psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/51_sales_demo_extension.sql
\set demo_sales_skip_coupon_events true
\set demo_sales_only true
\set demo_sales_from '2026-12-03'
\set demo_sales_through '2026-12-31'

-- 이전 버전으로 이미 보충한 줄도 재실행 시 바로잡는다. 실제 장부가 있는 줄은 보존한다.
-- 보충 범위의 장부 없는 줄은 미연결 줄까지 함께 제외해 재시도로 차감되지 않게 한다.
UPDATE sales_order_item i
SET deduct_status = 'NEEDS_FIX', processing_error = 'DEMO_SALES_ONLY', updated_at = now()
FROM sales_order o JOIN integration p ON p.integration_id = o.integration_id AND p.store_id = o.store_id
JOIN store s ON s.store_id = o.store_id JOIN member m ON m.member_id = s.member_id
WHERE i.sales_order_id = o.sales_order_id AND i.store_id = o.store_id
  AND m.login_id IN ('demo-office', 'demo-campus', 'demo-home')
  AND p.provider = 'TOSS_PLACE' AND p.auth_ref LIKE 'demo-ref-POS-%'
  AND o.raw_payload @> '{"demo":true}'::jsonb
  AND o.business_date BETWEEN :'demo_sales_from'::date AND :'demo_sales_through'::date
  AND o.external_order_id LIKE (CASE m.login_id WHEN 'demo-office' THEN 'A' WHEN 'demo-campus' THEN 'B' ELSE 'C' END)
      || '-' || to_char(o.business_date, 'YYYYMMDD') || '-%'
  AND i.deduct_status IN ('DONE', 'NEEDS_FIX', 'PENDING')
  AND i.processing_error IS DISTINCT FROM 'DEMO_SALES_ONLY'
  AND NOT EXISTS (SELECT 1 FROM inventory_transaction t WHERE t.sales_order_item_id = i.sales_order_item_id);

\ir ../50_sales.sql
