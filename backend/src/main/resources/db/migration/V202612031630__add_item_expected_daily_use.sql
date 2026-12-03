-- 처음 시작하는 품목의 부족 기준 (#327 후속)
--   판매 기록이 7일 미만인 품목은 사장님이 넣은 하루 예상 사용량 × 보호 기간 × 1.5 로 자동 기준을 정한다
--   판매 기록이 쌓이면(7일 이상) 실제 소모로 계산하므로 이 값은 쓰지 않는다 (지우지 않고 둔다)
ALTER TABLE item
  ADD COLUMN expected_daily_use DECIMAL(19,3) CONSTRAINT ck_item_expected_daily_use CHECK (expected_daily_use > 0);

COMMENT ON COLUMN item.expected_daily_use IS '사장님이 넣은 하루 예상 사용량 (관리 단위). 판매 기록 7일 미만 품목의 자동 부족 기준에 쓴다. NULL이면 모름';
