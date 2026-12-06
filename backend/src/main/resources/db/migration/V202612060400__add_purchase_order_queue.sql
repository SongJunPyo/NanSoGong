-- 쇼핑몰별 주문 대기 (#464 · #457 결정 6). 온라인 쇼핑몰(BROWSER) 후보를 승인하면 그 쇼핑몰의 주문 대기 발주(READY_TO_SEND) 하나에 줄로 모은다.
-- 승인은 줄마다 둔다 (발주의 approval_id 는 NULL). 줄 배송비는 그 후보를 따로 샀을 때의 배송비이고, 주문 대기 금액 상한 = Σ(줄 금액 + 줄 배송비).
ALTER TABLE purchase_order_item
    ADD COLUMN approval_id  BIGINT REFERENCES approval (approval_id),
    ADD COLUMN shipping_fee DECIMAL(19,2) CHECK (shipping_fee >= 0);

COMMENT ON COLUMN purchase_order_item.approval_id IS '이 줄을 승인한 결정 (쇼핑몰 주문 대기 줄). 승인 하나에 줄 하나. 그 밖의 줄은 NULL';
COMMENT ON COLUMN purchase_order_item.shipping_fee IS '이 줄의 후보를 따로 샀을 때의 배송비 (쇼핑몰 주문 대기 줄, 금액 상한 계산용). 그 밖의 줄은 NULL';

CREATE UNIQUE INDEX uq_purchase_order_item_approval ON purchase_order_item (approval_id) WHERE approval_id IS NOT NULL;

-- 쇼핑몰마다 열린 주문 대기는 하나 (승인 하나 = 발주 하나였던 예전 쇼핑몰 승인 발주는 approval_id 가 있어 빠진다)
CREATE UNIQUE INDEX uq_purchase_order_open_queue ON purchase_order (store_id, supplier_id)
    WHERE order_method = 'BROWSER' AND status = 'READY_TO_SEND' AND approval_id IS NULL;

COMMENT ON COLUMN purchase_order.approval_id IS '발주에 사용한 승인 (승인 하나 = 발주 하나). 쇼핑몰 주문 대기는 NULL (승인은 줄마다 purchase_order_item.approval_id), 승인 없이 이미 주문한 내용을 등록한 경우도 NULL';

-- 쇼핑몰 승인 때 만들던 보내기 실행 요청은 처리하는 작업이 없다. 주문서는 주문 대기에서 [주문서 만들기]로 만든다 (#408).
-- 나중에 쇼핑몰 보내기 작업이 생겨도 예전 요청이 나가지 않게 다시 보내지 않는 실패로 닫는다
UPDATE execution
SET exec_status     = 'FAILED',
    error_msg       = '쇼핑몰 발주는 주문 대기에서 주문서를 만들어 보내요 (#464)',
    runtime_context = COALESCE(runtime_context, '{}'::jsonb) || '{"retryable": false}'::jsonb,
    resolved_at     = now(),
    updated_at      = now()
WHERE operation = 'PURCHASE_ORDER_SEND'
  AND exec_status = 'PENDING'
  AND request_body ->> 'orderMethod' = 'BROWSER';
