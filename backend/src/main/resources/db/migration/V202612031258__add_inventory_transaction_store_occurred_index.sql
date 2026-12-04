-- 재고 장부를 매장 · 발생 시각으로 읽는 조회용 인덱스 (#327)
--   부족 기준 산정이 매장 품목을 잠근 채 과거 90일 날별 소모 · 첫 판매일을 집계한다 (InventoryTransactionRepository.sumDailyUseByStore ·
--   findFirstSaleByStoreId). 인덱스가 없으면 장부 전체를 훑어 잠금 시간이 길어진다
CREATE INDEX idx_inventory_transaction_store_occurred ON inventory_transaction (store_id, occurred_at);
