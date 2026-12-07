-- 단골 가게(MANUAL) 발주 제안 → 연락 → 실제 주문 입력 (#423 · #552).
-- 단골 가게 품목은 Spring 이 AI 없이 발주 필요량으로 제안을 만들고, 승인하면 그 가게의 주문 대기(READY_TO_SEND · MANUAL)에 모은다.
-- 사장님이 가게에 연락해 주문한 뒤 실제 수량 · 단가를 입력하면(manual-result) 발주가 REQUESTED 가 된다.

-- 1. AI 없이 Spring 이 만든 제안 버전 (AI_GENERATED 로 두면 사실과 다르다)
ALTER TABLE suggestion DROP CONSTRAINT suggestion_change_source_check;
ALTER TABLE suggestion ADD CONSTRAINT suggestion_change_source_check
    CHECK (change_source IN ('AI_GENERATED', 'OWNER_EDITED', 'REGENERATE_REQUESTED', 'REANALYZED', 'SYSTEM_GENERATED'));
COMMENT ON COLUMN suggestion.change_source IS 'AI_GENERATED AI생성 / OWNER_EDITED 사장님수정 / REGENERATE_REQUESTED 재생성요청 / REANALYZED 재분석 / SYSTEM_GENERATED 서버 계산(단골 가게 발주 제안). 이 버전을 만든 주체';

-- 2. 단가를 모르는 단골 가게 줄 (그 가게에서 산 적이 없음). 0원으로 채우지 않는다. 주문 결과를 입력하면 채워진다
ALTER TABLE purchase_order ALTER COLUMN subtotal DROP NOT NULL;
ALTER TABLE purchase_order ALTER COLUMN total_amount DROP NOT NULL;
ALTER TABLE purchase_order_item ALTER COLUMN unit_price DROP NOT NULL;
COMMENT ON COLUMN purchase_order.subtotal IS '상품 금액. 단가를 모르는 줄이 있는 단골 가게 주문 대기(결과 입력 전)만 NULL';
COMMENT ON COLUMN purchase_order.total_amount IS '총액. 단가를 모르는 줄이 있는 단골 가게 주문 대기(결과 입력 전)만 NULL';
COMMENT ON COLUMN purchase_order_item.unit_price IS '구매 단위 1개 단가. 단가를 모르는 단골 가게 주문 대기 줄(결과 입력 전)만 NULL';

-- 3. 열린 주문 대기는 매장 · 거래처마다 하나: 쇼핑몰(BROWSER)에 단골 가게(MANUAL)를 더한다.
--    직접 발주(MANUAL)는 REQUESTED 로 만들어서 여기에 걸리지 않는다
DROP INDEX uq_purchase_order_open_queue;
CREATE UNIQUE INDEX uq_purchase_order_open_queue ON purchase_order (store_id, supplier_id)
    WHERE order_method IN ('BROWSER', 'MANUAL') AND status = 'READY_TO_SEND' AND approval_id IS NULL;
