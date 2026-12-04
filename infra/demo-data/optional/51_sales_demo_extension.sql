-- 세 데모 매장의 2026-12-03~12-31 판매·결제·환불·판매 유형을 보충한다.
-- 전체 load.sh/00_reset.sql을 실행하지 않는다. 기존 주문·결제·재고 장부와 수집 완료일은 변경하지 않는다.
-- 50_sales.sql은 이미 생성된 날짜를 건너뛰고 이번 배치의 주문에만 결제 행을 만든다.
-- 미래 행은 raw_payload.demo=true인 시연 자료이며 매출 조회는 서버 현재 시각 이후의 주문/취소를 제외한다.
-- psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/51_sales_demo_extension.sql
\set demo_sales_skip_coupon_events true
\set demo_sales_from '2026-12-03'
\set demo_sales_through '2026-12-31'
\ir ../50_sales.sql
