-- 매출 조회(구현-5-1 · 5-2)가 매장 · 영업일로 찾아서 인덱스를 추가한다.
--   기간 합계 · 날짜별 · 시간대별 · 첫 판매 영업일 조회가 모두 store_id = ? 와 business_date 기간(또는 min)으로 찾는다
--   지금은 (integration_id, external_order_id) UNIQUE 뿐이라 매장 · 날짜 조회가 표 전체를 읽는다 (데모 데이터: 매장 3곳 · 3년치)
--   Flyway 가 트랜잭션 안에서 실행하므로 CONCURRENTLY 는 쓰지 않는다
CREATE INDEX idx_sales_order_store_business_date ON sales_order (store_id, business_date);
