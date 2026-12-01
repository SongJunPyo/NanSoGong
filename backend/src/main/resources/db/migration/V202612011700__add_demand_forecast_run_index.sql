-- 같은 실행(매장 · 버전 · data_as_of)을 이미 저장했는지 확인하는 조회용 (#204 리뷰).
-- 예측을 실행할 때마다 행이 쌓여 표가 계속 커진다. 기존 UQ 는 menu_id 로 시작해서 이 조회에 쓰이지 않는다
CREATE INDEX idx_demand_forecast_store_version_data_as_of ON demand_forecast (store_id, model_version, data_as_of);
