-- 직접 확인한 쿠폰 변경은 새 승인·쿠폰 버전으로 남기며 원 조건·사용 장부는 보존한다.
ALTER TABLE approval ALTER COLUMN suggestion_id DROP NOT NULL;
ALTER TABLE coupon
    ADD COLUMN creation_source VARCHAR(10) NOT NULL DEFAULT 'AI' CHECK (creation_source IN ('AI', 'OWNER')),
    ADD COLUMN management_status VARCHAR(12) NOT NULL DEFAULT 'ACTIVE' CHECK (management_status IN ('ACTIVE', 'STOPPED', 'REPLACED')),
    ADD COLUMN parent_coupon_id BIGINT REFERENCES coupon(coupon_id),
    ADD COLUMN revision INTEGER NOT NULL DEFAULT 1 CHECK (revision >= 1),
    ADD COLUMN stopped_at TIMESTAMPTZ,
    ADD COLUMN request_fingerprint VARCHAR(64),
    ADD CONSTRAINT ck_coupon_management_stopped CHECK ((management_status = 'ACTIVE') = (stopped_at IS NULL)),
    ADD CONSTRAINT ck_coupon_parent CHECK (parent_coupon_id IS NULL OR parent_coupon_id <> coupon_id);
CREATE UNIQUE INDEX uq_coupon_replacement ON coupon(parent_coupon_id) WHERE parent_coupon_id IS NOT NULL;
COMMENT ON COLUMN coupon.management_status IS 'ACTIVE 운영 / STOPPED 사장님 취소 / REPLACED 새 조건으로 대체';
COMMENT ON COLUMN coupon.parent_coupon_id IS '수정 전 쿠폰. 과거 조건과 사용 기록은 원 행에 보존';
COMMENT ON COLUMN coupon.request_fingerprint IS '동일 수정 요청의 본문 일치 확인 SHA-256';
