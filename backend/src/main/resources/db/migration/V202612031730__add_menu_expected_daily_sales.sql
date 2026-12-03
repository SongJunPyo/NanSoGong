-- 신메뉴 하루 예상 판매량 (#327 후속)
--   판매 기록이 14일 쌓이기 전 신메뉴는 수요 예측이 없다. 재고 부족 기준이 그 메뉴 몫을 채울 때
--   출시 후 실제 판매가 아직 없으면 이 값(하루 몇 개 · 몇 잔)을 쓴다. 신메뉴 등록 · 메뉴 수정 화면에서 받는다
ALTER TABLE menu
  ADD COLUMN expected_daily_sales INTEGER CONSTRAINT ck_menu_expected_daily_sales CHECK (expected_daily_sales > 0);

COMMENT ON COLUMN menu.expected_daily_sales IS '사장님이 넣은 하루 예상 판매량 (개 · 잔). 예측 없는 신메뉴의 재고 부족 기준 계산에 쓴다. NULL이면 모름';
