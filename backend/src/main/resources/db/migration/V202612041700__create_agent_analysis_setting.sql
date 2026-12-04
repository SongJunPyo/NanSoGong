-- 회원별 매출 AI 분석 설정 (#304): 꺼 둔 분석 분류.
--   분석은 매장 단위로 모든 분류를 한 번에 만들고, 이 설정은 결과를 보여 줄 때 거르는 데에만 쓴다 (AI 호출 수와 무관).
--   매장 분리 규칙(db.md)에 따라 회원 × 매장마다 한 행. 행이 없으면 모든 분류를 보여 준다
CREATE TABLE agent_analysis_setting (
  agent_analysis_setting_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  member_id                  BIGINT NOT NULL REFERENCES member (member_id),
  store_id                   BIGINT NOT NULL REFERENCES store (store_id),
  disabled_categories        VARCHAR(30)[] NOT NULL DEFAULT '{}',
  created_at                 TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at                 TIMESTAMPTZ NOT NULL DEFAULT now(),
  CONSTRAINT uq_agent_analysis_setting_member_store UNIQUE (member_id, store_id)
);

COMMENT ON TABLE agent_analysis_setting IS '회원별 매출 AI 분석 설정 (회원 × 매장당 한 행)';
COMMENT ON COLUMN agent_analysis_setting.agent_analysis_setting_id IS '분석 설정 ID';
COMMENT ON COLUMN agent_analysis_setting.member_id IS '회원';
COMMENT ON COLUMN agent_analysis_setting.store_id IS '매장';
COMMENT ON COLUMN agent_analysis_setting.disabled_categories IS '꺼 둔 분석 분류 코드 (SALES_TREND · COST_LABOR · PROMOTION · PURCHASE_INVENTORY · CASH_FLOW). 값 검증은 서버 DTO가 한다';
COMMENT ON COLUMN agent_analysis_setting.created_at IS '생성 시각';
COMMENT ON COLUMN agent_analysis_setting.updated_at IS '수정 시각 (앱에서 갱신)';
