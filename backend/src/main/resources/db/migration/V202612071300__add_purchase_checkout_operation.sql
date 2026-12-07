-- 쇼핑몰 주문서 만들기 실행 (#408, #457): [주문서 만들기] 한 번 = 실행 하나 (PURCHASE_CHECKOUT).
-- approval_id 는 주문 대기 첫 줄의 승인(대표), 줄별 승인은 request_body.items[].approvalId. 명령 기록 · 결제 확인은 runtime_context.
ALTER TABLE execution DROP CONSTRAINT execution_operation_check;
ALTER TABLE execution ADD CONSTRAINT execution_operation_check
    CHECK (operation IN ('PURCHASE_ORDER_SEND', 'PURCHASE_CHECKOUT', 'COUPON_CREATE', 'COUPON_UPDATE'));
COMMENT ON COLUMN execution.operation IS 'PURCHASE_ORDER_SEND 발주전송 / PURCHASE_CHECKOUT 쇼핑몰주문서 / COUPON_CREATE 쿠폰등록 / COUPON_UPDATE 쿠폰변경';
