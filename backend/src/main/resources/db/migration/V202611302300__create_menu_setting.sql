-- 매장별 메뉴 설정 (#133): 신메뉴 추천 판매가 계산에 쓰는 목표 원가율.
--   추천 판매가 = 레시피 원가 ÷ (목표 원가율 / 100), 100원 단위 반올림. 행이 없으면 서버 기본값(30%)으로 계산하고 화면에 '기본값'으로 표시한다
CREATE TABLE menu_setting (
  menu_setting_id   BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  store_id          BIGINT NOT NULL UNIQUE REFERENCES store (store_id),
  target_cost_rate  DECIMAL(5,2) NOT NULL CHECK (target_cost_rate > 0 AND target_cost_rate <= 100),
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

COMMENT ON TABLE menu_setting IS '매장별 메뉴 설정 (매장당 한 행)';
COMMENT ON COLUMN menu_setting.menu_setting_id IS '메뉴 설정 ID';
COMMENT ON COLUMN menu_setting.store_id IS '매장 (매장당 하나)';
COMMENT ON COLUMN menu_setting.target_cost_rate IS '목표 원가율 % (0 초과 100 이하, 소수 둘째 자리). 신메뉴 추천 판매가 계산에 쓴다';
COMMENT ON COLUMN menu_setting.created_at IS '생성 시각';
COMMENT ON COLUMN menu_setting.updated_at IS '수정 시각 (앱에서 갱신)';
