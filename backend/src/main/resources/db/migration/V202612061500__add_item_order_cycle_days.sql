-- 품목별 주문 주기 (목표 확보 수량 = 배송 기간 + 주문 주기 일 치)
--   지금까지는 모든 품목을 정기 검토 7일로 계산했다. 빨리 상하는 디저트 · 빵은 2 ~ 3일마다 주문하므로 품목마다 정한다
--   모델이 14일만 예측해서 7일까지 (배송 기간 + 7 이 예측 길이 안에 들게)
ALTER TABLE item
  ADD COLUMN order_cycle_days SMALLINT NOT NULL DEFAULT 7 CHECK (order_cycle_days BETWEEN 1 AND 7);

COMMENT ON COLUMN item.order_cycle_days IS '주문 주기 (일). 목표 확보 수량은 주 거래처 배송 기간 + 이 값 일 치. 1 ~ 7, 기본 7';
