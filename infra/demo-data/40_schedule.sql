-- 📅 운영 일정 (판매 패턴과 같은 기간). 다가올 일정(오늘 + 90일)도 넣어 수요 예측에 쓴다
--   모닝컵 (데모 매장 5개 모두): 휴가철 · 연말 감소
--   end_at 은 미포함 = 마지막 날의 다음 날 00:00 (한국 시간)
SET TIME ZONE 'Asia/Seoul';

CREATE TEMP TABLE demo_s AS
SELECT v.code, s.store_id FROM (VALUES ('A', 'demo-office'), ('A', 'demo-office2'), ('A', 'demo-office3'), ('A', 'demo-office4'), ('A', 'demo-office5')) AS v(code, login_id)
JOIN member m ON m.login_id = v.login_id JOIN store s ON s.member_id = m.member_id;

INSERT INTO schedule (store_id, source, external_ref, schedule_type, title, start_at, end_at, is_all_day,
                      location, expected_impact, is_hidden, memo, created_at, updated_at)
SELECT d.store_id, x.source, CASE WHEN x.source = 'EVENT_API' THEN x.ref || '-' || y END,
       x.kind, y || ' ' || x.title, x.start_d, x.end_d + 1, true, x.location, x.impact, false, NULL, now(), now()
FROM generate_series(extract(year FROM current_date)::int - 4, extract(year FROM current_date)::int) AS y
CROSS JOIN LATERAL (VALUES
  ('A', 'MANUAL',    NULL,         'OTHER',       '여름 휴가철',     make_date(y, 7, 27),  make_date(y, 8, 9),         NULL,           'DECREASE'),
  ('A', 'MANUAL',    NULL,         'OTHER',       '연말 단축근무',   make_date(y, 12, 24), make_date(y, 12, 31),       NULL,           'DECREASE')
) AS x(code, source, ref, kind, title, start_d, end_d, location, impact)
JOIN demo_s d ON d.code = x.code
WHERE x.end_d >= current_date - 1095 AND x.start_d < current_date + 90;
