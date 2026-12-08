-- 시연 매장 A 모닝컵(demo-office)을 실제 토스 POS(iPad)에 다시 연결한다.
-- 기본 load.sh 는 연동 줄을 지우고 DEMO-POS-… 가맹점 · 키 없음으로 다시 넣어서, 실제 POS 플러그인이 401(키 없음) · 403(가맹점 다름)을 받는다.
-- load.sh 뒤에 같은 DB 에서 이 파일만 실행한다:
--   psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/12_toss_pos_real_link.sql
--   가맹점이 다르면: psql -v merchant_id=123456 ... (기본값은 시연 POS 의 merchantId)
-- 그다음 사장님 앱(demo-office)에서 토스 POS 플러그인 키를 다시 발급해 POS 플러그인 설정에 넣는다.
--   키는 SHA-256 해시만 저장해서 SQL 로 넣을 수 없다.
SELECT :{?merchant_id} AS has_merchant_id \gset
\if :has_merchant_id
\else
\set merchant_id '767189'
\endif
SET TIME ZONE 'Asia/Seoul';

CREATE TEMP TABLE real_pos_store ON COMMIT DROP AS
SELECT s.store_id, i.integration_id
FROM member m JOIN store s ON s.member_id = m.member_id
JOIN integration i ON i.store_id = s.store_id AND i.provider = 'TOSS_PLACE'
WHERE m.login_id = 'demo-office';

-- 모닝컵 토스 연동이 정확히 하나여야 한다 (load.sh 를 먼저 실행)
DO $$
BEGIN
  IF (SELECT count(*) FROM real_pos_store) <> 1 THEN
    RAISE EXCEPTION 'demo-office 토스 연동이 1개가 아닙니다. load.sh 를 먼저 실행하세요';
  END IF;
END $$;

-- 1) 같은 가맹점을 쓰던 다른 매장의 연동(점검 매장 등)은 비운다: UNIQUE (provider, external_store_id)
UPDATE integration i
SET external_store_id = 'RELEASED-' || i.integration_id, plugin_key_hash = NULL, plugin_key_issued_at = NULL, updated_at = now()
WHERE i.provider = 'TOSS_PLACE' AND i.external_store_id = :'merchant_id'
  AND i.integration_id <> (SELECT integration_id FROM real_pos_store);

-- 2) 모닝컵 토스 연동의 가맹점을 실제 merchantId 로 바꾼다
--    auth_ref(demo-ref-POS-…)는 그대로 둔다: 판매 보충 SQL(51_…)이 이 값으로 데모 POS 를 찾는다
UPDATE integration i
SET external_store_id = :'merchant_id', updated_at = now()
FROM real_pos_store r
WHERE i.integration_id = r.integration_id;

-- 3) 실제 POS 메뉴 이름 → 데모 메뉴 연결. 플러그인은 장바구니 메뉴 이름(앞뒤 공백 제외)으로 메뉴를 찾는다
--    데모 판매가 쓰는 M001… 줄은 그대로 두고 이름 줄을 더한다. 실제 POS 에 메뉴를 더 만들면 이 목록에 같은 이름으로 더한다
--    시연 POS 메뉴 중 말차라떼 · 바닐라 크림 콜드브루 · 크로플은 모닝컵에 같은 메뉴가 없어 연결하지 않는다 (쿠폰 대상 아님)
INSERT INTO pos_menu_mapping (store_id, integration_id, pos_menu_code, pos_option_code, pos_name, menu_id, status, created_at, updated_at)
SELECT r.store_id, r.integration_id, v.pos_name, '', v.pos_name, mn.menu_id, 'MAPPED', now(), now()
FROM (VALUES
  -- (POS 메뉴 이름, 난소공 메뉴 이름)
  ('아메리카노', '아메리카노'),
  ('카페라떼',   '카페라떼'),
  ('라떼',       '카페라떼'),
  ('바닐라라떼', '바닐라라떼')
) AS v(pos_name, menu_name)
CROSS JOIN real_pos_store r
JOIN menu mn ON mn.store_id = r.store_id AND mn.name = v.menu_name AND mn.menu_type = 'MENU'
ON CONFLICT DO NOTHING;

SELECT i.integration_id, i.store_id, i.external_store_id,
       (SELECT count(*) FROM pos_menu_mapping pm
        WHERE pm.integration_id = i.integration_id AND pm.pos_menu_code !~ '^[MO][0-9]{3}$') AS real_pos_menus
FROM integration i JOIN real_pos_store r ON r.integration_id = i.integration_id;
