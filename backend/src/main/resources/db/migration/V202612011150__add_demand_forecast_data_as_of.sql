-- 수요 예측을 실행할 때마다 새 행으로 쌓는다 (#100, docs/rules/ai.md 수요 예측)
-- data_as_of = Spring 이 입력 판매량을 집계한 시각. 조회는 (메뉴, 날짜, 버전)마다 data_as_of 가 가장 늦은 행
ALTER TABLE demand_forecast ADD COLUMN data_as_of TIMESTAMPTZ;
UPDATE demand_forecast SET data_as_of = created_at;   -- 기존 행(데모 데이터)은 저장 시각으로 채운다
ALTER TABLE demand_forecast ALTER COLUMN data_as_of SET NOT NULL;   -- NULL 이면 UNIQUE 가 중복을 막지 못한다

ALTER TABLE demand_forecast DROP CONSTRAINT demand_forecast_menu_id_target_date_model_version_key;
ALTER TABLE demand_forecast ADD CONSTRAINT uq_demand_forecast_menu_date_version_as_of
  UNIQUE (menu_id, target_date, model_version, data_as_of);

COMMENT ON COLUMN demand_forecast.menu_id IS '기본 메뉴 (target_date·model_version·data_as_of 와 묶어서 UQ)';
COMMENT ON COLUMN demand_forecast.data_as_of IS '입력 판매량을 집계한 시각 (예측 요청의 dataAsOf). 같은 메뉴·날짜·버전이면 가장 늦은 행을 쓴다';
