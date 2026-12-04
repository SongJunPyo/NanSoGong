-- 판매 항목별 주문 유형 (#358 리뷰). 토스는 줄마다 매장 · 포장을 준다. 한 주문에 섞이면 주문 order_type 은 UNKNOWN 이라
-- 재고 차감이 매장 · 포장 전용 레시피 줄을 고르지 못한다. 줄의 유형을 따로 둔다. NULL 이면 주문의 order_type 을 쓴다 (기존 행 포함).
ALTER TABLE sales_order_item
    ADD COLUMN order_type VARCHAR(10) CHECK (order_type IN ('DINE_IN', 'TAKEOUT', 'DELIVERY', 'UNKNOWN'));

COMMENT ON COLUMN sales_order_item.order_type IS '이 줄의 주문 유형 (DINE_IN · TAKEOUT · DELIVERY · UNKNOWN). NULL 이면 주문(sales_order.order_type)을 따른다';
