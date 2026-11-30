-- 판매 항목별 재료 원가 조회(#146 InventoryCostService.saleCosts)가 판매 항목 번호 목록으로 장부를 찾아서 인덱스를 추가한다.
--   지금은 (idempotency_key, item_id) UNIQUE 뿐이라 sales_order_item_id 조회가 표 전체를 읽는다
--   취소 환원(InventoryDeductService.applyCancel)의 판매 항목별 조회도 같은 인덱스를 쓴다
--   Flyway 가 트랜잭션 안에서 실행하므로 CONCURRENTLY 는 쓰지 않는다
CREATE INDEX idx_inventory_transaction_sales_order_item ON inventory_transaction (sales_order_item_id);
