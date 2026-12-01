-- 레시피 저장 시 AI 제안 연결 (#83, #78 결정).
--   AI 초안을 보고 저장한 레시피 행이 어느 제안(버전)에서 왔는지 남긴다. 사장님이 직접 만든 레시피는 NULL
--   줄마다 출처(source)는 지금은 항상 OWNER 다. 고친 내역은 구현-6-9 에서 제안 ↔ 저장된 레시피를 비교해 계산한다
--   같은 매장 제안인지 · 그 메뉴의 초안인지는 서비스에서 확인한다 (FK 는 매장까지 확인하지 않는다)
ALTER TABLE recipe_item ADD COLUMN suggestion_id BIGINT REFERENCES suggestion (suggestion_id);

COMMENT ON COLUMN recipe_item.suggestion_id IS '이 레시피를 저장할 때 본 AI 제안 (레시피 초안). 직접 만든 레시피는 NULL';
