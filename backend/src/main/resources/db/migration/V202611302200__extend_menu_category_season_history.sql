-- 메뉴 관리 확장 (UF-15): 카테고리 · 시즌 · 사이즈 · HOT/ICE · 삭제 · 가격 변경 기록.
--   menu.category 는 그대로 이름(문자열)이다. menu_category 는 그 이름의 상위 분류(음료 · 푸드)와 시즌 여부를 담는다
--   (POS 에서 들어온 메뉴는 등록되지 않은 카테고리 이름을 가질 수 있다)
--   삭제는 행을 지우지 않고 deleted_at 만 남긴다 (지난 판매 · 레시피 · POS 연결이 이 메뉴를 가리킨다)

CREATE TABLE menu_category (
  menu_category_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  store_id          BIGINT NOT NULL REFERENCES store (store_id),
  name              VARCHAR(50) NOT NULL,
  menu_group        VARCHAR(10) NOT NULL CHECK (menu_group IN ('DRINK', 'FOOD')),
  seasonal          BOOLEAN NOT NULL DEFAULT FALSE,
  created_at        TIMESTAMPTZ NOT NULL DEFAULT now(),
  updated_at        TIMESTAMPTZ NOT NULL DEFAULT now()
);

-- 같은 매장에서 대소문자만 다른 이름도 막는다
CREATE UNIQUE INDEX uq_menu_category_store_name ON menu_category (store_id, lower(name));

COMMENT ON TABLE menu_category IS '매장의 메뉴 카테고리 (menu.category 이름의 상위 분류 · 시즌 여부)';
COMMENT ON COLUMN menu_category.menu_category_id IS '메뉴 카테고리 ID';
COMMENT ON COLUMN menu_category.store_id IS '매장';
COMMENT ON COLUMN menu_category.name IS '카테고리 이름. menu.category 와 같은 값';
COMMENT ON COLUMN menu_category.menu_group IS 'DRINK 음료 / FOOD 푸드';
COMMENT ON COLUMN menu_category.seasonal IS '시즌 카테고리면 메뉴마다 판매 시작 · 종료 월이 필요하다';
COMMENT ON COLUMN menu_category.created_at IS '생성 시각';
COMMENT ON COLUMN menu_category.updated_at IS '수정 시각 (앱에서 갱신)';

ALTER TABLE menu
  ADD COLUMN season_start_month SMALLINT,
  ADD COLUMN season_end_month   SMALLINT,
  ADD COLUMN sizes              VARCHAR(10)[] NOT NULL DEFAULT '{}',
  ADD COLUMN temperatures       VARCHAR(10)[] NOT NULL DEFAULT '{}',
  ADD COLUMN deleted_at         TIMESTAMPTZ,
  ADD CONSTRAINT ck_menu_season CHECK (
    (season_start_month IS NULL AND season_end_month IS NULL)
    OR (season_start_month BETWEEN 1 AND 12 AND season_end_month BETWEEN 1 AND 12)),
  ADD CONSTRAINT ck_menu_sizes CHECK (sizes <@ ARRAY['SMALL', 'REGULAR', 'LARGE']::VARCHAR(10)[]),
  ADD CONSTRAINT ck_menu_temperatures CHECK (temperatures <@ ARRAY['HOT', 'ICE']::VARCHAR(10)[]);

COMMENT ON COLUMN menu.season_start_month IS '시즌 판매 시작 월 (1~12). 시즌 메뉴가 아니면 NULL';
COMMENT ON COLUMN menu.season_end_month IS '시즌 판매 종료 월 (1~12). 시작 월보다 작으면 해를 넘긴다 (12월~4월)';
COMMENT ON COLUMN menu.sizes IS '판매 사이즈: SMALL / REGULAR / LARGE. 없으면 빈 배열';
COMMENT ON COLUMN menu.temperatures IS '지원 온도: HOT / ICE. 없으면 빈 배열';
COMMENT ON COLUMN menu.deleted_at IS '삭제 시각. NULL 이면 삭제되지 않음. 복구하면 다시 NULL';

CREATE TABLE menu_price_history (
  menu_price_history_id  BIGINT GENERATED ALWAYS AS IDENTITY PRIMARY KEY,
  store_id               BIGINT NOT NULL REFERENCES store (store_id),
  menu_id                BIGINT NOT NULL REFERENCES menu (menu_id),
  before_price           DECIMAL(19,2) NOT NULL,
  after_price            DECIMAL(19,2) NOT NULL,
  changed_at             TIMESTAMPTZ NOT NULL DEFAULT now()
);

CREATE INDEX ix_menu_price_history_menu ON menu_price_history (menu_id, changed_at DESC);

COMMENT ON TABLE menu_price_history IS '메뉴 판매가 변경 기록 (앱에서 바꾼 것만)';
COMMENT ON COLUMN menu_price_history.menu_price_history_id IS '가격 변경 기록 ID';
COMMENT ON COLUMN menu_price_history.store_id IS '매장. 부모 행과 같은 값 (매장 분리 확인용, AGENTS.md 3-2)';
COMMENT ON COLUMN menu_price_history.menu_id IS '기본 메뉴';
COMMENT ON COLUMN menu_price_history.before_price IS '바꾸기 전 판매가 (원)';
COMMENT ON COLUMN menu_price_history.after_price IS '바꾼 뒤 판매가 (원)';
COMMENT ON COLUMN menu_price_history.changed_at IS '바꾼 시각';
