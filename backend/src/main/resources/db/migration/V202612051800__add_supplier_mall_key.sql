-- 제휴 쇼핑몰 거래처 잇기 (#463 · #452 · #457). 발주 제안이 제휴몰(app.purchase.partner-malls) 후보를 찾을 때,
-- 그 쇼핑몰을 이 매장이 거래처로 등록했는지를 이름이 아니라 이 칸으로 안다. 등록 안 된 제휴몰 후보를 승인하면 DISCOVERED 거래처를 만들며 채운다.
ALTER TABLE supplier
    ADD COLUMN mall_key VARCHAR(50);

COMMENT ON COLUMN supplier.mall_key IS '제휴 쇼핑몰 키 (설정 app.purchase.partner-malls 의 key). 그 쇼핑몰 거래처면 값, 아니면 NULL. 매장 안에서 유일';

CREATE UNIQUE INDEX uq_supplier_store_mall_key ON supplier (store_id, mall_key) WHERE mall_key IS NOT NULL;
