-- 입출금 조회(#69, PR #77 리뷰)가 매장 · 거래 시각으로 찾아서 인덱스를 추가한다.
--   날짜별 합계 · 거래 내역 · 가장 이른 거래 날짜 조회가 모두 store_id = ? 와 txn_at 기간(또는 min)으로 찾는다
--   거래가 쌓이기 전에 넣는다. Flyway 가 트랜잭션 안에서 실행하므로 CONCURRENTLY 는 쓰지 않는다 (지금은 표가 작아 잠금이 짧다)
CREATE INDEX idx_bank_transaction_store_txn_at ON bank_transaction (store_id, txn_at);
