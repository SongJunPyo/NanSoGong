-- 👤 사장님 5명 · 각자의 개인 매장 · 연동 (POS · 금융)
--   모두 같은 A 모닝컵 (오피스). 심사위원마다 계정 하나씩 (demo-office ~ demo-office5). 매출은 50_sales 가 demo-office 것을 그대로 복사한다
--   실제 토스 POS 는 demo-office 에만 연결한다 (optional/12_toss_pos_real_link.sql)
--   id 는 GENERATED ALWAYS 라 직접 넣지 않는다. 데모 데이터는 member.login_id 로 찾는다
--   🚨 단, demo-office 의 매장 번호(store_id)는 1 로 고정한다: 수요 예측 모델(lgbm-v2)이 매장 번호를 피처로 쓰고,
--      학습 때 본 모닝컵 번호가 1 이다 (ai/models/lgbm-v2/meta.json). 나머지 4개는 자동 번호라 모델 대신 같은 요일 평균으로 예측한다
--   🚨 password_hash 는 서버 PasswordEncoder(BCrypt) 로 만든 값으로 바꾼다 (평문 금지). 5개 계정 모두 demo-office 와 같은 비밀번호
--   이름 · 전화번호 · 사업자번호는 모두 가짜
SET TIME ZONE 'Asia/Seoul';

INSERT INTO member (login_id, password_hash, name, phone, lock_settings, status, phone_verified_at, created_at, updated_at) VALUES
('demo-office',  '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '김하늘', '010-0000-9001', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-office2', '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '김하늘', '010-0000-9002', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-office3', '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '김하늘', '010-0000-9003', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-office4', '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '김하늘', '010-0000-9004', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-office5', '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '김하늘', '010-0000-9005', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now());

-- 자동 번호 카운터를 지금 가장 큰 번호 이상으로 맞춘다 (아래 nextval 이 남아 있는 매장 번호와 겹치지 않게)
SELECT setval(pg_get_serial_sequence('store', 'store_id'),
              GREATEST((SELECT max(store_id) FROM store),
                       COALESCE(pg_sequence_last_value(pg_get_serial_sequence('store', 'store_id')::regclass), 0), 1));

INSERT INTO store (store_id, member_id, biz_reg_no, biz_name, owner_name, business_opened_on, verify_status, verified_at,
                   name, category, address, open_hours, closed_days, coupon_settings, onboarding_status, created_at, updated_at)
OVERRIDING SYSTEM VALUE
SELECT COALESCE(v.store_id, nextval(pg_get_serial_sequence('store', 'store_id'))), m.member_id, v.biz_reg_no, v.name, m.name, current_date - 1200, 'VERIFIED', current_date - 1100,
       v.name, v.category, v.address, v.open_hours::jsonb, '[]'::jsonb, v.coupon_settings::jsonb,
       '{"integration":true,"items":true,"initialStock":true,"recipe":true,"menuMapping":true}'::jsonb,
       current_date - 1100, now()
FROM (VALUES
  (1, 'demo-office', '1000000001', '모닝컵', '카페', '서울특별시 중구 을지로 100',
   '{"mon":["07:00","20:00"],"tue":["07:00","20:00"],"wed":["07:00","20:00"],"thu":["07:00","20:00"],"fri":["07:00","20:00"],"sat":["10:00","18:00"],"sun":["10:00","18:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  (NULL::bigint, 'demo-office2', '1000000002', '모닝컵', '카페', '서울특별시 중구 을지로 100',
   '{"mon":["07:00","20:00"],"tue":["07:00","20:00"],"wed":["07:00","20:00"],"thu":["07:00","20:00"],"fri":["07:00","20:00"],"sat":["10:00","18:00"],"sun":["10:00","18:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  (NULL::bigint, 'demo-office3', '1000000003', '모닝컵', '카페', '서울특별시 중구 을지로 100',
   '{"mon":["07:00","20:00"],"tue":["07:00","20:00"],"wed":["07:00","20:00"],"thu":["07:00","20:00"],"fri":["07:00","20:00"],"sat":["10:00","18:00"],"sun":["10:00","18:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  (NULL::bigint, 'demo-office4', '1000000004', '모닝컵', '카페', '서울특별시 중구 을지로 100',
   '{"mon":["07:00","20:00"],"tue":["07:00","20:00"],"wed":["07:00","20:00"],"thu":["07:00","20:00"],"fri":["07:00","20:00"],"sat":["10:00","18:00"],"sun":["10:00","18:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  (NULL::bigint, 'demo-office5', '1000000005', '모닝컵', '카페', '서울특별시 중구 을지로 100',
   '{"mon":["07:00","20:00"],"tue":["07:00","20:00"],"wed":["07:00","20:00"],"thu":["07:00","20:00"],"fri":["07:00","20:00"],"sat":["10:00","18:00"],"sun":["10:00","18:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}')
) AS v(store_id, login_id, biz_reg_no, name, category, address, open_hours, coupon_settings)
JOIN member m ON m.login_id = v.login_id
ORDER BY v.login_id;

-- 직접 넣은 번호와 현재 카운터 중 큰 값으로 맞춘다 (초기화로 지운 옛 번호를 다시 발급하지 않게)
SELECT setval(pg_get_serial_sequence('store', 'store_id'),
              GREATEST((SELECT max(store_id) FROM store),
                       COALESCE(pg_sequence_last_value(pg_get_serial_sequence('store', 'store_id')::regclass), 0)));

-- auth_ref 는 가짜 참조값 (인증 원문은 DB 에 넣지 않는다). 오픈뱅킹은 60일 뒤 토큰 만료 → 만료 안내 데모
--   금융의 data_scope 코드와 sync_state 의 status 값은 가정 (스키마에 정해진 값 없음)
INSERT INTO integration (store_id, provider, status, external_store_id, external_user_ref, auth_ref, token_expires_at,
                         data_scope, capabilities, connected_at, disconnected_at, last_synced_at, last_error, sync_state,
                         created_at, updated_at)
SELECT s.store_id, p.provider, 'CONNECTED', 'DEMO-' || p.code || '-' || s.biz_reg_no,
       CASE WHEN p.provider = 'OPEN_BANKING' THEN 'demo-user-' || s.biz_reg_no END,
       'demo-ref-' || p.code || '-' || s.biz_reg_no,
       CASE WHEN p.provider = 'OPEN_BANKING' THEN (current_date + 60)::timestamptz END,
       p.data_scope::jsonb, p.capabilities::jsonb,
       current_date - 1096, NULL, now(), NULL,
       (SELECT jsonb_object_agg(k, jsonb_build_object('completeThrough', (current_date - 1)::text,
                                                      'status', 'SUCCEEDED', 'lastAttemptAt', now()::text))
        FROM jsonb_array_elements_text(p.sync_keys::jsonb) AS k),
       current_date - 1096, now()
FROM store s JOIN member m ON m.member_id = s.member_id
CROSS JOIN (VALUES
  ('TOSS_PLACE',   'POS', '["ORDER","PAYMENT","MENU","OPTION","COUPON_USE"]',
   '{"couponSync":true,"orderSend":false,"correctionSend":false}', '["order","payment","menu","couponUse"]'),
  ('OPEN_BANKING', 'FIN', '["ACCOUNT","TRANSACTION"]',
   '{"couponSync":false,"orderSend":false,"correctionSend":false}', '["account","transaction"]')
) AS p(provider, code, data_scope, capabilities, sync_keys)
WHERE m.login_id IN ('demo-office', 'demo-office2', 'demo-office3', 'demo-office4', 'demo-office5');
