-- 재고 장부를 품목 · 발생 시각으로 읽는 조회용 인덱스 (#443)
--   재고 현황(InventoryStockService.summariesOf)이 품목마다 "마지막 기준점 이후 변동 합"(sumChangeSinceLatestBaseByStoreId)과
--   "마지막 변동 시각"(findLastChangeByStoreId)을 구한다. 인덱스가 없으면 장부 전체를 훑는다 (공용 DB 매장 1: 352ms → 3ms).
--   qty_delta 를 INCLUDE 해서 변동 합도 표를 읽지 않고 인덱스만으로 끝낸다
CREATE INDEX idx_inventory_transaction_item_occurred ON inventory_transaction (item_id, occurred_at) INCLUDE (qty_delta);
