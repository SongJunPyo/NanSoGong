-- 🎟️ 승인된 쿠폰 1개씩 (AI 제안 → 사장님 승인 → POS 등록 성공). 28일 전부터 운영 중
--   한가한 시간대를 채우는 쿠폰: 모닝컵 평일 오후 (데모 매장 5개 모두 같은 쿠폰)
--   A 예산: 이 쿠폰 15만 원 (1,000원 × 150장, 월 쿠폰 예산 30만 원의 절반). 50_sales 의 사용률로 끝날 때쯤 약 2/3 를 쓴다
--   conditions · payload 의 키 모양은 가정 (camelCase). 유형별 계약이 정해지면 맞춘다
SET TIME ZONE 'Asia/Seoul';

CREATE TEMP TABLE demo_coupon AS
SELECT s.store_id, s.member_id, i.integration_id AS pos_integration_id, v.*
FROM (VALUES
  ('A', '평일 오후 음료 1,000원 할인',   '오후 1~6시 주문이 오전 피크의 1/3 수준',
   '{"menus":"음료 전체","discount":{"type":"AMOUNT","value":1000},"days":["mon","tue","wed","thu","fri"],"hours":["13:00","18:00"],"minOrder":4000,"perOrderLimit":1}')
) AS v(code, name, reason, conditions)
JOIN member m ON m.login_id IN ('demo-office', 'demo-office2', 'demo-office3', 'demo-office4', 'demo-office5')
JOIN store s  ON s.member_id = m.member_id
JOIN integration i ON i.store_id = s.store_id AND i.provider = 'TOSS_PLACE';

INSERT INTO suggestion (store_id, workflow_key, version, parent_suggestion_id, change_source, change_reason,
                        suggestion_type, urgency_level, priority, title, summary, payload, evidence, status,
                        business_date, langsmith_trace_id, added_menu_id, created_at, updated_at)
SELECT c.store_id, 'coupon-' || c.store_id || '-1', 1, NULL, 'AI_GENERATED', NULL,
       'COUPON', 'NORMAL', 2, c.name, c.reason,
       c.conditions::jsonb || jsonb_build_object('validFrom', (current_date - 28)::text, 'validTo', (current_date + 2)::text, 'budget', CASE c.code WHEN 'A' THEN 150000 ELSE 300000 END),
       jsonb_build_object('basis', c.reason, 'expectedEffect', '해당 시간대 주문 +10~15%', 'asOf', (current_date - 31)::text),
       'APPROVED', current_date - 31, NULL, NULL, current_date - 31, now()
FROM demo_coupon c;

INSERT INTO approval (store_id, suggestion_id, decided_by_member_id, decision, reason, approved_scope, decided_at, created_at)
SELECT c.store_id, sg.suggestion_id, c.member_id, 'APPROVED', NULL, sg.payload,
       (current_date - 30) + time '10:00', (current_date - 30) + time '10:00'
FROM demo_coupon c JOIN suggestion sg ON sg.workflow_key = 'coupon-' || c.store_id || '-1' AND sg.version = 1;

INSERT INTO coupon (store_id, approval_id, integration_id, name, conditions, valid_from, valid_to, issue_qty, usage_limit_qty,
                    pos_sync_status, pos_coupon_code, pos_synced_at, workflow_key, created_at, updated_at)
SELECT c.store_id, a.approval_id, c.pos_integration_id, c.name,
       -- POS 플러그인이 읽는 키(CouponPosPluginService.condition)를 함께 둔다. 없으면 POS 장바구니에 쿠폰이 뜨지 않는다
       c.conditions::jsonb || jsonb_build_object(
         'menuIds', (SELECT COALESCE(jsonb_agg(mn.menu_id ORDER BY mn.menu_id), '[]'::jsonb) FROM menu mn
                     WHERE mn.store_id = c.store_id AND mn.menu_type = 'MENU'
                       AND (c.code = 'B' OR mn.category = ANY (CASE c.code WHEN 'A' THEN ARRAY['커피', '음료'] ELSE ARRAY['디저트'] END))),
         'discountType', c.conditions::jsonb -> 'discount' ->> 'type',
         'discountValue', (c.conditions::jsonb -> 'discount' ->> 'value')::numeric,
         'daysOfWeek', (SELECT jsonb_agg(upper(d)) FROM jsonb_array_elements_text(c.conditions::jsonb -> 'days') d),
         'timeRanges', jsonb_build_array(jsonb_build_object('start', c.conditions::jsonb -> 'hours' ->> 0, 'end', c.conditions::jsonb -> 'hours' ->> 1))),
       current_date - 28, current_date + 2, NULL, CASE c.code WHEN 'A' THEN 150 ELSE 400 END, 'SYNCED', 'C-' || c.code || '-001',
       (current_date - 30) + time '10:05', 'coupon-' || c.store_id || '-1', (current_date - 30) + time '10:01', now()
FROM demo_coupon c
JOIN suggestion sg ON sg.workflow_key = 'coupon-' || c.store_id || '-1' AND sg.version = 1
JOIN approval a    ON a.suggestion_id = sg.suggestion_id;

INSERT INTO execution (store_id, approval_id, purchase_order_id, coupon_id, operation, idempotency_key, exec_status, scope_check,
                       request_body, external_ref, result_summary, error_msg, langsmith_trace_id, runtime_context,
                       executed_at, last_checked_at, resolved_at, created_at, updated_at)
SELECT cp.store_id, cp.approval_id, NULL, cp.coupon_id, 'COUPON_CREATE', 'COUPON_CREATE:' || cp.workflow_key, 'SUCCEEDED',
       '{"withinScope":true,"checked":["discount","hours","budget"]}'::jsonb,
       cp.conditions, cp.pos_coupon_code, '{"registered":true}'::jsonb, NULL, NULL, NULL,
       (current_date - 30) + time '10:02', (current_date - 30) + time '10:05', NULL, (current_date - 30) + time '10:02', now()
FROM coupon cp WHERE cp.store_id IN (SELECT store_id FROM demo_coupon);
