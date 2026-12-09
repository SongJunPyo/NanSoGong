-- 데모 매장(모닝컵 다섯 매장 + 있으면 demo-park · demo-station)의 2026-12-03~12-31 판매·결제·환불·판매 유형을 보충한다.
-- 전체 load.sh/00_reset.sql을 실행하지 않는다. 기존 금액·결제·재고 장부와 수집 완료일은 변경하지 않는다.
-- 50_sales.sql은 이미 생성된 날짜를 건너뛰고 이번 배치의 주문에만 결제 행을 만든다.
-- 미래 행은 raw_payload.demo=true인 시연 자료이며 매출 조회는 서버 현재 시각 이후의 주문/취소를 제외한다.
-- psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/51_sales_demo_extension.sql
\set demo_sales_skip_coupon_events true
\set demo_sales_only true
\set demo_sales_from '2026-12-03'
\set demo_sales_through '2026-12-31'

-- 이전 버전의 보충 줄도 정정한다. 재고 작업과 같은 주문 행을 먼저 잠근다.
-- 별도 문장의 UPDATE는 잠금 대기 중 커밋된 장부까지 다시 확인한 뒤 상태를 바꾼다.
CREATE TEMP TABLE demo_sales_only_order ON COMMIT DROP AS
SELECT o.sales_order_id
FROM sales_order o JOIN integration p ON p.integration_id = o.integration_id AND p.store_id = o.store_id
JOIN store s ON s.store_id = o.store_id JOIN member m ON m.member_id = s.member_id
WHERE m.login_id IN ('demo-office', 'demo-office2', 'demo-office3', 'demo-office4', 'demo-office5', 'demo-park', 'demo-station')
  AND p.provider = 'TOSS_PLACE' AND p.auth_ref LIKE 'demo-ref-POS-%'
  AND o.raw_payload @> '{"demo":true}'::jsonb
  AND o.business_date BETWEEN :'demo_sales_from'::date AND :'demo_sales_through'::date
  AND o.external_order_id LIKE (CASE WHEN m.login_id LIKE 'demo-office%' THEN 'A'
                                       WHEN m.login_id = 'demo-park' THEN 'D' ELSE 'E' END)
      || '-' || to_char(o.business_date, 'YYYYMMDD') || '-%'
ORDER BY o.sales_order_id FOR UPDATE OF o;

-- 보충 범위의 장부 없는 줄은 미연결 줄까지 함께 제외한다. 실제 장부와 그 줄의 상태는 보존한다.
UPDATE sales_order_item i
SET deduct_status = 'NEEDS_FIX', processing_error = 'DEMO_SALES_ONLY', updated_at = now()
FROM demo_sales_only_order o
WHERE i.sales_order_id = o.sales_order_id
  AND i.deduct_status IN ('DONE', 'NEEDS_FIX', 'PENDING')
  AND i.processing_error IS DISTINCT FROM 'DEMO_SALES_ONLY'
  AND NOT EXISTS (SELECT 1 FROM inventory_transaction t WHERE t.sales_order_item_id = i.sales_order_item_id);

\ir ../50_sales.sql
