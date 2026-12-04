-- 품목별 부족 기준(발주 검토 기준) 사장님 설정 (#327)
--   reorder_point 는 그대로 "최종 기준"이다: 직접 지정이면 manual_reorder_point, 자동이면 매일 산정한 자동 기준 (policy_basis.autoReorderPoint)
--   reorder_buffer_days = 보호 기간(주 거래처 배송 기간 + 여유 일수)의 여유 일수. 모델이 14일만 예측해서 7일까지
ALTER TABLE item
  ADD COLUMN reorder_mode         VARCHAR(10)   NOT NULL DEFAULT 'AUTO' CHECK (reorder_mode IN ('AUTO', 'MANUAL')),
  ADD COLUMN reorder_buffer_days  SMALLINT      NOT NULL DEFAULT 1 CHECK (reorder_buffer_days BETWEEN 0 AND 7),
  ADD COLUMN manual_reorder_point DECIMAL(19,3) CHECK (manual_reorder_point >= 0),
  ADD CONSTRAINT ck_item_reorder_manual CHECK ((reorder_mode = 'MANUAL') = (manual_reorder_point IS NOT NULL));

COMMENT ON COLUMN item.reorder_mode IS '부족 기준 모드 AUTO 자동 산정 / MANUAL 사장님 직접 지정';
COMMENT ON COLUMN item.reorder_buffer_days IS '자동 산정 보호 기간의 여유 일수 (주 거래처 배송 기간 + 이 값). 0 ~ 7, 기본 1';
COMMENT ON COLUMN item.manual_reorder_point IS '사장님이 직접 정한 부족 기준 (관리 단위). MANUAL 일 때만 있다';
COMMENT ON COLUMN item.reorder_point IS '현재 발주 검토 기준(최종 부족 기준) 수량. MANUAL 이면 manual_reorder_point, AUTO 면 자동 기준. NULL이면 미산정';
