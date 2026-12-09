-- 👤 사장님 5명 · 각자의 개인 매장 · 연동 3종 (POS · 거래처 · 금융)
--   A 모닝컵 (오피스) · B 공강커피 (대학가) · C 오후의 디저트 (주거지) · D 한강피크닉 (공원 앞) · E 역전빵집 (역 앞 베이커리)
--   D · E 는 수요 예측 모델(lgbm-v2)이 학습 때 보지 못한 매장이라 번호를 고정하지 않는다 (자동 번호, 예측은 같은 요일 평균 BASELINE)
--   id 는 GENERATED ALWAYS 라 직접 넣지 않는다. 데모 데이터는 member.login_id 로 찾는다
--   🚨 단, 매장 번호(store_id)는 1 · 2 · 3 으로 고정한다: 수요 예측 모델(lgbm-v2)이 매장 번호를 피처로 쓰고,
--      학습 때 본 번호가 1 ~ 3 이다 (ai/models/lgbm-v2/meta.json). 번호가 바뀌면 모델 대신 같은 요일 평균으로 예측한다
--   🚨 password_hash 는 서버 PasswordEncoder(BCrypt) 로 만든 값으로 바꾼다 (평문 금지)
--   이름 · 전화번호 · 사업자번호는 모두 가짜
SET TIME ZONE 'Asia/Seoul';

INSERT INTO member (login_id, password_hash, name, phone, lock_settings, status, phone_verified_at, created_at, updated_at) VALUES
('demo-office', '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '김하늘', '010-0000-9001', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-campus', '$2a$10$J.CrXVVwXs7cBoK31ufQzeVw/x4MMHx9gPD4El7z6mU0qpvlx3J42', '이도윤', '010-0000-9002', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-home',   '$2a$10$kzR8WcRfkMZIWsWVcdFVfeU5VbqyAF4CC15i/V1JVK/Ts432AjBH2', '박서아', '010-0000-9003', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
-- D · E 비밀번호는 demo-office 와 같은 해시 (같은 비밀번호)
('demo-park',    '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '최강물', '010-0000-9004', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now()),
('demo-station', '$2a$10$HPUYsZ5AnQLRNfrZjOKasuBGFQPNFXR9Q6YqSU4THl/ema8qzfeiG', '정새벽', '010-0000-9005', NULL, 'ACTIVE', current_date - 1100, current_date - 1100, now());

INSERT INTO store (store_id, member_id, biz_reg_no, biz_name, owner_name, business_opened_on, verify_status, verified_at,
                   name, category, address, open_hours, closed_days, coupon_settings, onboarding_status, created_at, updated_at)
OVERRIDING SYSTEM VALUE
SELECT v.store_id, m.member_id, v.biz_reg_no, v.name, m.name, current_date - 1200, 'VERIFIED', current_date - 1100,
       v.name, v.category, v.address, v.open_hours::jsonb, '[]'::jsonb, v.coupon_settings::jsonb,
       '{"integration":true,"items":true,"initialStock":true,"recipe":true,"menuMapping":true}'::jsonb,
       current_date - 1100, now()
FROM (VALUES
  (1, 'demo-office', '1000000001', '모닝컵', '카페', '서울특별시 중구 을지로 100',
   '{"mon":["07:00","20:00"],"tue":["07:00","20:00"],"wed":["07:00","20:00"],"thu":["07:00","20:00"],"fri":["07:00","20:00"],"sat":["10:00","18:00"],"sun":["10:00","18:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  (2, 'demo-campus', '1000000002', '공강커피', '카페', '서울특별시 서대문구 연세로 100',
   '{"mon":["09:00","23:00"],"tue":["09:00","23:00"],"wed":["09:00","23:00"],"thu":["09:00","23:00"],"fri":["09:00","23:00"],"sat":["09:00","23:00"],"sun":["09:00","23:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":200000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  (3, 'demo-home', '1000000003', '오후의 디저트', '디저트카페', '서울특별시 노원구 상계로 100',
   '{"mon":["10:00","22:00"],"tue":["10:00","22:00"],"wed":["10:00","22:00"],"thu":["10:00","22:00"],"fri":["10:00","22:00"],"sat":["10:00","22:00"],"sun":["10:00","22:00"]}',
   '{"goal":"SLOW_DAYS","monthlyBudget":300000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}')
) AS v(store_id, login_id, biz_reg_no, name, category, address, open_hours, coupon_settings)
JOIN member m ON m.login_id = v.login_id;

-- 직접 넣은 번호와 현재 카운터 중 큰 값으로 맞춘다 (초기화로 지운 옛 번호를 다시 발급하지 않게)
SELECT setval(pg_get_serial_sequence('store', 'store_id'),
              GREATEST((SELECT max(store_id) FROM store),
                       COALESCE(pg_sequence_last_value(pg_get_serial_sequence('store', 'store_id')::regclass), 0)));

-- D · E: 매장 번호는 자동 (모델 피처 대상이 아니다). 위에서 카운터를 맞춘 뒤에 넣어야 1 ~ 3 과 겹치지 않는다
--   D 한강피크닉: 공원 앞 테이크아웃 카페. 주말 · 봄가을 · 축제에 몰리고 겨울 · 장마에 줄어든다
--   E 역전빵집: 역 앞 베이커리 카페. 평일 출근 · 퇴근 두 번 몰리고 주말 · 공휴일에 줄어든다
INSERT INTO store (member_id, biz_reg_no, biz_name, owner_name, business_opened_on, verify_status, verified_at,
                   name, category, address, open_hours, closed_days, coupon_settings, onboarding_status, created_at, updated_at)
SELECT m.member_id, v.biz_reg_no, v.name, m.name, current_date - 1200, 'VERIFIED', current_date - 1100,
       v.name, v.category, v.address, v.open_hours::jsonb, '[]'::jsonb, v.coupon_settings::jsonb,
       '{"integration":true,"items":true,"initialStock":true,"recipe":true,"menuMapping":true}'::jsonb,
       current_date - 1100, now()
FROM (VALUES
  ('demo-park', '1000000004', '한강피크닉', '카페', '서울특별시 영등포구 여의동로 100',
   '{"mon":["10:00","22:00"],"tue":["10:00","22:00"],"wed":["10:00","22:00"],"thu":["10:00","22:00"],"fri":["10:00","22:00"],"sat":["10:00","22:00"],"sun":["10:00","22:00"]}',
   '{"goal":"SLOW_DAYS","monthlyBudget":200000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}'),
  ('demo-station', '1000000005', '역전빵집', '베이커리카페', '서울특별시 관악구 남부순환로 100',
   '{"mon":["07:00","22:00"],"tue":["07:00","22:00"],"wed":["07:00","22:00"],"thu":["07:00","22:00"],"fri":["07:00","22:00"],"sat":["09:00","21:00"],"sun":["09:00","21:00"]}',
   '{"goal":"SLOW_HOURS","monthlyBudget":250000,"excludedMenuIds":[],"excludedHours":[],"readjustLimit":1}')
) AS v(login_id, biz_reg_no, name, category, address, open_hours, coupon_settings)
JOIN member m ON m.login_id = v.login_id;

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
WHERE m.login_id IN ('demo-office', 'demo-campus', 'demo-home', 'demo-park', 'demo-station');
