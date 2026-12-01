-- ======================================================================
-- AI 메뉴 개선 추천 (#185, 결정 #122): 원가 · 이익이 나빠진 메뉴의 이름 · 참고 판매가 제안
-- 1. 메뉴 설정에 그룹별 목표 원가율 (우유 없는 음료 · 우유 든 음료 · 디저트)
--    그룹 값이 없으면 매장 기본 목표 원가율, 그것도 없으면 서버 기본값(30%)을 쓴다.
--    그룹 값만 먼저 저장할 수 있게 기본 목표 원가율을 비울 수 있게 바꾼다 (비면 서버 기본값).
-- 2. AI 작업 종류에 MENU_IMPROVE_SUGGEST 추가
-- ======================================================================

ALTER TABLE menu_setting ALTER COLUMN target_cost_rate DROP NOT NULL;

ALTER TABLE menu_setting
  ADD COLUMN drink_cost_rate      DECIMAL(5,2) CHECK (drink_cost_rate > 0 AND drink_cost_rate <= 100),
  ADD COLUMN milk_drink_cost_rate DECIMAL(5,2) CHECK (milk_drink_cost_rate > 0 AND milk_drink_cost_rate <= 100),
  ADD COLUMN dessert_cost_rate    DECIMAL(5,2) CHECK (dessert_cost_rate > 0 AND dessert_cost_rate <= 100);

COMMENT ON COLUMN menu_setting.target_cost_rate IS '매장 기본 목표 원가율 %. NULL 이면 서버 기본값 30';
COMMENT ON COLUMN menu_setting.drink_cost_rate IS '우유 없는 음료 목표 원가율 %. NULL 이면 매장 기본 목표 원가율';
COMMENT ON COLUMN menu_setting.milk_drink_cost_rate IS '우유 든 음료(기본 레시피에 품목 분류 유제품) 목표 원가율 %. NULL 이면 매장 기본 목표 원가율';
COMMENT ON COLUMN menu_setting.dessert_cost_rate IS '디저트(푸드 카테고리) 목표 원가율 %. NULL 이면 매장 기본 목표 원가율';

ALTER TABLE ai_job DROP CONSTRAINT ai_job_job_type_check;
ALTER TABLE ai_job ADD CONSTRAINT ai_job_job_type_check CHECK (job_type IN (
  'RECIPE_DRAFT', 'NEW_MENU_SUGGEST', 'MENU_IMPROVE_SUGGEST', 'PURCHASE_SUGGEST', 'PURCHASE_EXECUTE', 'COUPON_SUGGEST', 'OPERATIONS_ANALYSIS'));

COMMENT ON COLUMN ai_job.job_type IS 'RECIPE_DRAFT 레시피초안 / NEW_MENU_SUGGEST 신메뉴추천 / MENU_IMPROVE_SUGGEST 메뉴개선추천 / PURCHASE_SUGGEST 발주제안 / PURCHASE_EXECUTE 발주실행 / COUPON_SUGGEST 쿠폰제안 / OPERATIONS_ANALYSIS 운영분석';
