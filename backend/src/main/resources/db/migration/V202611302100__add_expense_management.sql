-- 비용 생성 재시도와 처리 이력을 비용 도메인 안에 보관한다.
ALTER TABLE expense ADD COLUMN request_key VARCHAR(100);
ALTER TABLE expense ADD COLUMN request_hash VARCHAR(64);
ALTER TABLE expense ADD COLUMN duplicate_of_expense_id BIGINT REFERENCES expense(expense_id);
ALTER TABLE expense ADD COLUMN replaces_expense_id BIGINT REFERENCES expense(expense_id);
ALTER TABLE expense ADD CONSTRAINT uq_expense_store_request UNIQUE (store_id, request_key);
ALTER TABLE expense ADD CONSTRAINT ck_expense_request CHECK (
  (request_key IS NULL AND request_hash IS NULL) OR
  (request_key IS NOT NULL AND request_hash IS NOT NULL AND request_hash ~ '^[0-9a-f]{64}$'));
ALTER TABLE expense ADD CONSTRAINT ck_expense_duplicate CHECK (
  duplicate_of_expense_id IS NULL OR (duplicate_of_expense_id <> expense_id AND status = 'EXCLUDED'));
CREATE INDEX idx_expense_store_period ON expense(store_id, period_start, period_end);
CREATE INDEX idx_expense_store_duplicates ON expense(store_id, category, amount) WHERE status = 'APPLIED';
CREATE INDEX idx_expense_replaces ON expense(store_id, replaces_expense_id) WHERE replaces_expense_id IS NOT NULL;

CREATE TABLE expense_confirmation (
  expense_confirmation_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  store_id BIGINT NOT NULL REFERENCES store(store_id) ON DELETE CASCADE,
  month DATE NOT NULL CHECK (extract(day FROM month) = 1),
  category VARCHAR(30) NOT NULL CHECK (category IN ('RENT','PAYROLL','FEE','UTILITY','OTHER')),
  status VARCHAR(20) NOT NULL CHECK (status IN ('UNCONFIRMED','CONFIRMED','NOT_APPLICABLE')),
  confirmed_by BIGINT REFERENCES member(member_id),
  confirmed_at TIMESTAMPTZ,
  UNIQUE (store_id, month, category),
  CHECK ((status = 'UNCONFIRMED' AND confirmed_by IS NULL AND confirmed_at IS NULL)
      OR (status <> 'UNCONFIRMED' AND confirmed_by IS NOT NULL AND confirmed_at IS NOT NULL))
);
COMMENT ON TABLE expense_confirmation IS '매장·월·분류별 운영 비용 입력 확인. 행 없음은 미확인';
COMMENT ON COLUMN expense_confirmation.month IS '한국 시간 기준월의 첫날';
COMMENT ON COLUMN expense_confirmation.status IS 'UNCONFIRMED 미확인 / CONFIRMED 입력 확인 / NOT_APPLICABLE 해당 없음';
COMMENT ON COLUMN expense.request_key IS '같은 매장 비용 생성 재시도의 중복 방지 키. 인증 토큰이 아님';
COMMENT ON COLUMN expense.request_hash IS '최초 생성 입력 SHA-256. 같은 키로 다른 입력을 보내면 거절';
COMMENT ON COLUMN expense.duplicate_of_expense_id IS '같은 비용으로 확인해 제외한 행의 최종 반영 비용';
COMMENT ON COLUMN expense.replaces_expense_id IS '급여 합계 교체 전 비용. 교체 결과 재조회와 재시도 확인에 사용';
