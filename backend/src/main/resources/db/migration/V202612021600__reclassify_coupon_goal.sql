-- 쿠폰 운영 목표 코드를 쿠폰 조건 칸 기준으로 다시 나눈다 (#258):
--   OFF_PEAK_SALES · REVISIT · NEW_CUSTOMER → SLOW_HOURS · SLOW_DAYS · SLOW_MENUS
-- Spring 은 목표를 CouponGoal.valueOf 로 읽으므로(옛 이름은 못 읽음) 저장된 값을 여기서 옮긴다.
-- 승인된 쿠폰의 조건 사본(coupon.conditions)은 승인 당시 기록이라 그대로 둔다.

-- 1) 운영 설정: OFF_PEAK_SALES · 한가한 시간대 매출 → SLOW_HOURS, 평일 매출 → SLOW_DAYS. REVISIT · NEW_CUSTOMER 는 맞는 코드가 없어 비운다
--    (비운 매장은 쿠폰 제안이 NO_COUPON_SETTINGS 로 보류되고, 설정 화면에서 목표를 다시 고른다)
UPDATE store
SET coupon_settings = jsonb_set(coupon_settings, '{goal}', to_jsonb(CASE coupon_settings ->> 'goal'
        WHEN '평일 매출' THEN 'SLOW_DAYS'::text ELSE 'SLOW_HOURS'::text END)),
    updated_at = now()
WHERE coupon_settings ->> 'goal' IN ('OFF_PEAK_SALES', '한가한 시간대 매출', '평일 매출');

UPDATE store
SET coupon_settings = jsonb_set(coupon_settings, '{goal}', 'null'::jsonb),
    updated_at = now()
WHERE coupon_settings ->> 'goal' IN ('REVISIT', 'NEW_CUSTOMER');

-- 2) 결정 전 쿠폰 제안의 조건(payload.goal): 승인 · 수정 때 CouponConditionRequest 로 다시 읽기 때문에 같이 옮긴다
UPDATE suggestion
SET payload = jsonb_set(payload, '{goal}', to_jsonb(CASE payload ->> 'goal'
        WHEN '평일 매출' THEN 'SLOW_DAYS'::text ELSE 'SLOW_HOURS'::text END)),
    updated_at = now()
WHERE suggestion_type = 'COUPON'
  AND status IN ('PENDING', 'ON_HOLD', 'NEEDS_FIX')
  AND payload ->> 'goal' IN ('OFF_PEAK_SALES', '한가한 시간대 매출', '평일 매출');

-- 3) 결정 전 제안 중 REVISIT · NEW_CUSTOMER 목표는 옮길 코드가 없어 승인 · 수정할 수 없다 → 만료로 닫는다 (다시 추천받는다)
UPDATE suggestion
SET status = 'EXPIRED',
    updated_at = now()
WHERE suggestion_type = 'COUPON'
  AND status IN ('PENDING', 'ON_HOLD', 'NEEDS_FIX')
  AND payload ->> 'goal' IN ('REVISIT', 'NEW_CUSTOMER');
