-- 저장 행이 없는 옵션 레시피도 저장 사실과 제안 연결을 남긴다 (#414).
CREATE TABLE recipe_version (
  recipe_version_id BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  store_id BIGINT NOT NULL REFERENCES store (store_id),
  menu_id BIGINT NOT NULL REFERENCES menu (menu_id),
  saved_at TIMESTAMPTZ NOT NULL,
  suggestion_id BIGINT REFERENCES suggestion (suggestion_id)
);

CREATE INDEX idx_recipe_version_store_menu_saved
  ON recipe_version (store_id, menu_id, saved_at, recipe_version_id);

ALTER TABLE recipe_item
  ADD COLUMN recipe_version_id BIGINT REFERENCES recipe_version (recipe_version_id);

CREATE INDEX idx_recipe_item_version ON recipe_item (recipe_version_id);

COMMENT ON TABLE recipe_version IS '메뉴 또는 옵션 레시피의 저장 버전. 빈 옵션 저장도 한 행을 남긴다';
COMMENT ON COLUMN recipe_version.suggestion_id IS '저장할 때 본 AI 제안. 직접 저장하면 NULL';
COMMENT ON COLUMN recipe_item.recipe_version_id IS '이 레시피 줄을 만든 저장 버전. 마이그레이션 이전 행은 NULL';
