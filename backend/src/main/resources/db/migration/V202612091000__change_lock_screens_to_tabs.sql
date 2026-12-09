-- 민감 정보 잠금의 잠글 화면을 하단 탭 단위(INVENTORY · MENU · FINANCE · COUPON)로 바꾼다
--   매출(SALES) · 매출 분석(SALES_ANALYSIS)은 금융(FINANCE) 탭에 있으므로 FINANCE 로 옮긴다. COUPON 은 그대로 둔다
UPDATE member
SET lock_settings = jsonb_set(lock_settings, '{screens}',
      CASE WHEN lock_settings->'screens' ?| ARRAY['SALES', 'SALES_ANALYSIS'] THEN '["FINANCE"]'::jsonb ELSE '[]'::jsonb END
      || CASE WHEN lock_settings->'screens' ? 'COUPON' THEN '["COUPON"]'::jsonb ELSE '[]'::jsonb END)
WHERE lock_settings ? 'screens';

