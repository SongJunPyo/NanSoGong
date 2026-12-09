-- ☕ 메뉴 · 옵션 · 레시피 · POS 메뉴 연결
--   POS 코드: 메뉴 M001…, 옵션 O001 (목업 mock/mappings/pos.json 과 같은 모양). M900 은 POS 에 새로 생긴 미연결 메뉴
--   포장 · 배달일 때만 컵 · 뚜껑(음료), 디저트 상자(C 디저트) → applies_to = TAKEOUT_DELIVERY
SET TIME ZONE 'Asia/Seoul';

CREATE TEMP TABLE demo_s AS
SELECT v.code, s.store_id, i.integration_id AS pos_integration_id
FROM (VALUES ('A', 'demo-office'), ('B', 'demo-campus'), ('C', 'demo-home'), ('D', 'demo-park'), ('E', 'demo-station')) AS v(code, login_id)
JOIN member m ON m.login_id = v.login_id JOIN store s ON s.member_id = m.member_id
JOIN integration i ON i.store_id = s.store_id AND i.provider = 'TOSS_PLACE';

-- ord = 적은 순서. A · B · C 의 기본 메뉴 번호(menu_id)를 이 순서대로 1 ~ 23 으로 고정한다 (아래 INSERT). D · E 는 자동 번호
CREATE TEMP TABLE demo_menu (code text, pos_code text, name text, category text, price numeric, spec text, parent_name text, ord serial);
INSERT INTO demo_menu (code, pos_code, name, category, price, spec, parent_name) VALUES
('A', 'M001', '아메리카노',     '커피',     4000, NULL,   NULL),
('A', 'M002', '카페라떼',       '커피',     4500, NULL,   NULL),
('A', 'M003', '바닐라라떼',     '커피',     5000, NULL,   NULL),
('A', 'M004', '콜드브루',       '커피',     5000, NULL,   NULL),
('A', 'M005', '에그샌드위치',   '베이커리', 5500, NULL,   NULL),
('A', 'M006', '크림치즈베이글', '베이커리', 4500, NULL,   NULL),
('A', 'M007', '치즈케이크',     '디저트',   6000, NULL,   NULL),
('A', 'M008', '초코쿠키',       '디저트',   3000, NULL,   NULL),
('A', 'O001', '샷 추가',        '옵션',      500, NULL,   '아메리카노'),
('B', 'M001', '아메리카노(L)',  '커피',     2500, '24oz', NULL),
('B', 'M002', '카페라떼(L)',    '커피',     3500, '24oz', NULL),
('B', 'M003', '아이스티',       '음료',     3000, NULL,   NULL),
('B', 'M004', '햄치즈토스트',   '베이커리', 4500, NULL,   NULL),
('B', 'M005', '에그토스트',     '베이커리', 4000, NULL,   NULL),
('B', 'M006', '크로플',         '디저트',   4000, NULL,   NULL),
('B', 'M007', '초코쿠키',       '디저트',   2000, NULL,   NULL),
('B', 'O001', '샷 추가',        '옵션',      500, NULL,   '아메리카노(L)'),
('C', 'M001', '아메리카노',     '커피',     4500, NULL,   NULL),
('C', 'M002', '카페라떼',       '커피',     5000, NULL,   NULL),
('C', 'M003', '딸기라떼',       '음료',     6000, NULL,   NULL),
('C', 'M004', '소금빵',         '베이커리', 3500, NULL,   NULL),
('C', 'M005', '크로플',         '디저트',   5500, NULL,   NULL),
('C', 'M006', '티라미수',       '디저트',   6500, NULL,   NULL),
('C', 'M007', '당근케이크',     '디저트',   6500, NULL,   NULL),
('C', 'M008', '마카롱',         '디저트',   2800, NULL,   NULL),
('C', 'O001', '휘핑 추가',      '옵션',      500, NULL,   '크로플'),
('D', 'M001', '아메리카노',     '커피',     4000, NULL,   NULL),
('D', 'M002', '카페라떼',       '커피',     4500, NULL,   NULL),
('D', 'M003', '레몬에이드',     '음료',     5000, NULL,   NULL),
('D', 'M004', '자몽에이드',     '음료',     5500, NULL,   NULL),
('D', 'M005', '핫도그',         '푸드',     4500, NULL,   NULL),
('D', 'M006', '츄러스',         '디저트',   3500, NULL,   NULL),
('D', 'O001', '샷 추가',        '옵션',      500, NULL,   '아메리카노'),
('E', 'M001', '아메리카노',     '커피',     3500, NULL,   NULL),
('E', 'M002', '카페라떼',       '커피',     4000, NULL,   NULL),
('E', 'M003', '소금빵',         '베이커리', 3000, NULL,   NULL),
('E', 'M004', '크루아상',       '베이커리', 3800, NULL,   NULL),
('E', 'M005', '단팥빵',         '베이커리', 2500, NULL,   NULL),
('E', 'M006', '햄치즈샌드위치', '베이커리', 5500, NULL,   NULL),
('E', 'M007', '에그타르트',     '디저트',   2500, NULL,   NULL),
('E', 'M008', '조각케이크',     '디저트',   5000, NULL,   NULL),
('E', 'O001', '샷 추가',        '옵션',      500, NULL,   '아메리카노'),
-- A 에 나중에 더한 메뉴 (24 ~ 29). 🚨 1 ~ 23 번호가 바뀌지 않게 항상 맨 뒤에 붙인다. 예측 모델이 모르는 번호라 이 메뉴만 같은 요일 평균으로 예측한다
('A', 'M009', '카페모카',       '커피',     5000, NULL,   NULL),
('A', 'M010', '콜드브루라떼',   '커피',     5500, NULL,   NULL),
('A', 'M011', '복숭아아이스티', '음료',     4000, NULL,   NULL),
('A', 'M012', '핫초코',         '음료',     4500, NULL,   NULL),
('A', 'M013', '딸기라떼',       '음료',     6000, NULL,   NULL),
('A', 'M014', '햄치즈샌드위치', '베이커리', 6000, NULL,   NULL);

-- 출시일 (며칠 전). 없으면 3년 전부터. 50_sales 는 menu.created_at 날짜부터 판다
--   딸기라떼는 겨울 한정 (12 ~ 3월만 판매, 50_sales demo_season)
CREATE TEMP TABLE demo_launch (code text, name text, days_ago int);
INSERT INTO demo_launch VALUES
('A', '카페모카', 720), ('A', '복숭아아이스티', 560), ('A', '콜드브루라떼', 400),
('A', '핫초코', 385), ('A', '딸기라떼', 385), ('A', '햄치즈샌드위치', 150);

-- 🚨 기본 메뉴 번호는 1 ~ 23 으로 고정한다 (A 1~8 · B 9~15 · C 16~23): 수요 예측 모델(lgbm-v2)이 메뉴 번호를 피처로 쓰고,
--    학습 때 본 번호가 1 ~ 23 이다 (ai/models/lgbm-v2/meta.json). 옵션 메뉴는 피처가 아니라 자동 번호 그대로
INSERT INTO menu (menu_id, store_id, name, category, price, spec, sale_status, source, menu_type, parent_menu_id, created_at, updated_at)
OVERRIDING SYSTEM VALUE
SELECT row_number() OVER (ORDER BY x.ord), d.store_id, x.name, x.category, x.price, x.spec, 'ON_SALE', 'POS', 'MENU', NULL,
       current_date - COALESCE(l.days_ago, 1096), now()
FROM demo_menu x JOIN demo_s d ON d.code = x.code
LEFT JOIN demo_launch l ON l.code = x.code AND l.name = x.name
WHERE x.parent_name IS NULL AND x.code IN ('A', 'B', 'C');

-- 직접 넣은 번호와 현재 카운터 중 큰 값으로 맞춘다 (옵션 메뉴 · 새 메뉴가 옛 번호를 다시 받지 않게)
SELECT setval(pg_get_serial_sequence('menu', 'menu_id'),
              GREATEST((SELECT max(menu_id) FROM menu),
                       COALESCE(pg_sequence_last_value(pg_get_serial_sequence('menu', 'menu_id')::regclass), 0)));

-- D · E 메뉴는 자동 번호 (모델이 학습 때 본 메뉴가 아니다)
INSERT INTO menu (store_id, name, category, price, spec, sale_status, source, menu_type, parent_menu_id, created_at, updated_at)
SELECT d.store_id, x.name, x.category, x.price, x.spec, 'ON_SALE', 'POS', 'MENU', NULL, current_date - 1096, now()
FROM demo_menu x JOIN demo_s d ON d.code = x.code WHERE x.parent_name IS NULL AND x.code IN ('D', 'E')
ORDER BY x.ord;

-- 메뉴가 쓰는 카테고리의 상위 분류 (메뉴 목록 · 분석의 음료 / 푸드 거르기). 시즌 카테고리는 없다
INSERT INTO menu_category (store_id, name, menu_group, seasonal)
SELECT DISTINCT d.store_id, x.category, CASE WHEN x.category IN ('커피', '음료') THEN 'DRINK' ELSE 'FOOD' END, FALSE
FROM demo_menu x JOIN demo_s d ON d.code = x.code WHERE x.parent_name IS NULL;

INSERT INTO menu (store_id, name, category, price, spec, sale_status, source, menu_type, parent_menu_id, created_at, updated_at)
SELECT d.store_id, x.name, x.category, x.price, x.spec, 'ON_SALE', 'POS', 'OPTION', p.menu_id, current_date - 1096, now()
FROM demo_menu x JOIN demo_s d ON d.code = x.code
JOIN menu p ON p.store_id = d.store_id AND p.name = x.parent_name AND p.menu_type = 'MENU'
WHERE x.parent_name IS NOT NULL;

-- 레시피: 메뉴 1개당 사용량 (관리 단위). 옵션은 기본 대비 증감량
CREATE TEMP TABLE demo_recipe (code text, menu_name text, item_name text, qty numeric, source text);
INSERT INTO demo_recipe VALUES
('A', '아메리카노', '원두', 18, 'OWNER'),
('A', '카페라떼', '원두', 18, 'OWNER'), ('A', '카페라떼', '우유', 200, 'OWNER'),
('A', '바닐라라떼', '원두', 18, 'OWNER'), ('A', '바닐라라떼', '우유', 200, 'OWNER'), ('A', '바닐라라떼', '바닐라시럽', 20, 'OWNER'),
('A', '콜드브루', '콜드브루원액', 120, 'OWNER'),
('A', '에그샌드위치', '식빵', 2, 'OWNER'), ('A', '에그샌드위치', '계란', 2, 'OWNER'),
('A', '크림치즈베이글', '베이글', 1, 'OWNER'), ('A', '크림치즈베이글', '크림치즈', 30, 'AI_DRAFT'),
('A', '치즈케이크', '치즈케이크', 1, 'OWNER'),
('A', '초코쿠키', '초코쿠키', 1, 'OWNER'),
('A', '샷 추가', '원두', 9, 'OWNER'),
('A', '카페모카', '원두', 18, 'OWNER'), ('A', '카페모카', '우유', 180, 'OWNER'), ('A', '카페모카', '초코소스', 30, 'OWNER'),
('A', '콜드브루라떼', '콜드브루원액', 60, 'OWNER'), ('A', '콜드브루라떼', '우유', 180, 'OWNER'),
('A', '복숭아아이스티', '아이스티파우더', 35, 'OWNER'),
('A', '핫초코', '초코소스', 40, 'OWNER'), ('A', '핫초코', '우유', 220, 'OWNER'),
('A', '딸기라떼', '딸기청', 60, 'OWNER'), ('A', '딸기라떼', '우유', 180, 'OWNER'),
('A', '햄치즈샌드위치', '식빵', 2, 'OWNER'), ('A', '햄치즈샌드위치', '햄', 1, 'OWNER'),
('A', '햄치즈샌드위치', '슬라이스치즈', 1, 'OWNER'), ('A', '햄치즈샌드위치', '계란', 1, 'OWNER'),
('B', '아메리카노(L)', '원두', 20, 'OWNER'),
('B', '카페라떼(L)', '원두', 20, 'OWNER'), ('B', '카페라떼(L)', '우유', 250, 'OWNER'),
('B', '아이스티', '아이스티파우더', 30, 'AI_DRAFT'),
('B', '햄치즈토스트', '식빵', 2, 'OWNER'), ('B', '햄치즈토스트', '햄', 1, 'OWNER'),
('B', '햄치즈토스트', '슬라이스치즈', 1, 'OWNER'), ('B', '햄치즈토스트', '버터', 5, 'OWNER'),
('B', '에그토스트', '식빵', 2, 'OWNER'), ('B', '에그토스트', '계란', 2, 'OWNER'), ('B', '에그토스트', '버터', 10, 'OWNER'),
('B', '크로플', '크로플생지', 1, 'OWNER'), ('B', '크로플', '버터', 5, 'OWNER'),
('B', '초코쿠키', '초코쿠키', 1, 'OWNER'),
('B', '샷 추가', '원두', 9, 'OWNER'),
('C', '아메리카노', '원두', 18, 'OWNER'),
('C', '카페라떼', '원두', 18, 'OWNER'), ('C', '카페라떼', '우유', 200, 'OWNER'),
('C', '딸기라떼', '딸기청', 50, 'OWNER'), ('C', '딸기라떼', '우유', 180, 'OWNER'),
('C', '소금빵', '소금빵생지', 1, 'OWNER'),
('C', '크로플', '크로플생지', 1, 'OWNER'), ('C', '크로플', '휘핑크림', 20, 'AI_DRAFT'),
('C', '티라미수', '티라미수', 1, 'OWNER'),
('C', '당근케이크', '당근케이크', 1, 'OWNER'),
('C', '마카롱', '마카롱', 1, 'OWNER'),
('C', '휘핑 추가', '휘핑크림', 20, 'OWNER'),
('D', '아메리카노', '원두', 18, 'OWNER'),
('D', '카페라떼', '원두', 18, 'OWNER'), ('D', '카페라떼', '우유', 200, 'OWNER'),
('D', '레몬에이드', '레몬청', 40, 'OWNER'), ('D', '레몬에이드', '탄산수', 250, 'OWNER'),
('D', '자몽에이드', '자몽청', 40, 'OWNER'), ('D', '자몽에이드', '탄산수', 250, 'AI_DRAFT'),
('D', '핫도그', '핫도그빵', 1, 'OWNER'), ('D', '핫도그', '소시지', 1, 'OWNER'),
('D', '츄러스', '츄러스', 1, 'OWNER'),
('D', '샷 추가', '원두', 9, 'OWNER'),
('E', '아메리카노', '원두', 18, 'OWNER'),
('E', '카페라떼', '원두', 18, 'OWNER'), ('E', '카페라떼', '우유', 200, 'OWNER'),
('E', '소금빵', '소금빵생지', 1, 'OWNER'),
('E', '크루아상', '크루아상생지', 1, 'OWNER'),
('E', '단팥빵', '단팥빵생지', 1, 'OWNER'),
('E', '햄치즈샌드위치', '식빵', 2, 'OWNER'), ('E', '햄치즈샌드위치', '햄', 1, 'OWNER'),
('E', '햄치즈샌드위치', '슬라이스치즈', 1, 'AI_DRAFT'),
('E', '에그타르트', '에그타르트', 1, 'OWNER'),
('E', '조각케이크', '조각케이크', 1, 'OWNER'),
('E', '샷 추가', '원두', 9, 'OWNER');

INSERT INTO recipe_item (store_id, menu_id, item_id, quantity, applies_to, source, valid_from, valid_to, created_at, updated_at)
SELECT d.store_id, m.menu_id, it.item_id, r.qty, 'ALL', r.source, current_date - 1096, NULL::timestamptz, current_date - 1096, now()
FROM demo_recipe r JOIN demo_s d ON d.code = r.code
JOIN menu m  ON m.store_id = d.store_id AND m.name = r.menu_name
JOIN item it ON it.store_id = d.store_id AND it.name = r.item_name
UNION ALL   -- 포장 · 배달 음료: 컵 · 뚜껑
SELECT d.store_id, m.menu_id, it.item_id, 1, 'TAKEOUT_DELIVERY', 'OWNER', current_date - 1096, NULL, current_date - 1096, now()
FROM demo_s d JOIN menu m ON m.store_id = d.store_id
JOIN item it ON it.store_id = d.store_id AND it.name IN ('일회용컵', '컵뚜껑')
WHERE m.menu_type = 'MENU' AND m.category IN ('커피', '음료')
UNION ALL   -- 포장 · 배달 디저트 (C): 상자
SELECT d.store_id, m.menu_id, it.item_id, 1, 'TAKEOUT_DELIVERY', 'OWNER', current_date - 1096, NULL, current_date - 1096, now()
FROM demo_s d JOIN menu m ON m.store_id = d.store_id
JOIN item it ON it.store_id = d.store_id AND it.name = '디저트포장박스'
WHERE d.code = 'C' AND m.category = '디저트'
UNION ALL   -- 포장 · 배달 빵 · 디저트 (E): 빵봉투
SELECT d.store_id, m.menu_id, it.item_id, 1, 'TAKEOUT_DELIVERY', 'OWNER', current_date - 1096, NULL, current_date - 1096, now()
FROM demo_s d JOIN menu m ON m.store_id = d.store_id
JOIN item it ON it.store_id = d.store_id AND it.name = '빵봉투'
WHERE d.code = 'E' AND m.category IN ('베이커리', '디저트');

INSERT INTO pos_menu_mapping (store_id, integration_id, pos_menu_code, pos_option_code, pos_name, menu_id, status, created_at, updated_at)
SELECT d.store_id, d.pos_integration_id, x.pos_code, '', x.name, m.menu_id, 'MAPPED', m.created_at, now()
FROM demo_menu x JOIN demo_s d ON d.code = x.code
JOIN menu m ON m.store_id = d.store_id AND m.name = x.name AND m.menu_type = 'MENU'
WHERE x.parent_name IS NULL
UNION ALL   -- 옵션: 소속 메뉴 코드 + 옵션 코드
SELECT d.store_id, d.pos_integration_id, px.pos_code, x.pos_code, x.name, m.menu_id, 'MAPPED', current_date - 1096, now()
FROM demo_menu x JOIN demo_s d ON d.code = x.code
JOIN demo_menu px ON px.code = x.code AND px.name = x.parent_name
JOIN menu m ON m.store_id = d.store_id AND m.name = x.name AND m.menu_type = 'OPTION'
UNION ALL   -- POS 에 새로 생긴 메뉴: 아직 미연결 → 판매 항목 NEEDS_FIX, 데이터 보완 제안
SELECT d.store_id, d.pos_integration_id, 'M900', '', '겨울 한정 라떼', NULL, 'UNMAPPED', current_date - 14, now()
FROM demo_s d;

-- 목표 원가율 (A 만, 사장님이 정한 값). 메뉴 개선 추천은 이 값과 28일 전 대비 이익 감소로 대상을 고른다
--   지금 데이터로는 콜드브루(콜드브루원액 21일 전 30% 인상 → 원가율 37%, 이익 12% 감소)와 치즈케이크(원가율 42%)가 대상이다
INSERT INTO menu_setting (store_id, target_cost_rate, drink_cost_rate, milk_drink_cost_rate, dessert_cost_rate, created_at, updated_at)
SELECT store_id, 32, 30, 32, 38, current_date - 300, current_date - 300 FROM demo_s WHERE code = 'A';
