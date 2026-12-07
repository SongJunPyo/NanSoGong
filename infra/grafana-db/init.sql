-- 📊 Grafana 운영 상황판 전용 읽기 전용 계정 (infra/README.md "모니터링")
--   관리자 계정(슈퍼유저 또는 CREATEROLE 이 있는 계정: dev DB_USER · 내 PC compose 의 postgres 계정)으로 실행한다. 직접 실행하지 않는다
--   실행하는 곳: dev compose grafana-db-init (infra/dev/update.sh 때마다), 내 PC compose grafana-db-init (monitoring 프로필)
--   psql 변수: grafana_user (계정 이름, compose 가 -v 로 넘긴다) · grafana_password (환경변수 GRAFANA_DB_PASSWORD 를 \getenv 로 읽는다)
--
--   만드는 것
--     - 계정: 로그인만 되는 일반 계정 (슈퍼유저 · 계정 생성 · DB 생성 권한 없음)
--     - 항상 읽기 전용 트랜잭션, 쿼리 하나 10초 제한 (상황판 쿼리가 업무 DB 를 붙잡지 않게)
--     - 아래 허용 목록의 칸만 SELECT. 🚨 개인정보 칸(이름 · 전화번호 · 사업자번호 · 주소)과 원문 JSON(payload · request_body · raw_payload)은 주지 않는다
--   매번 권한을 지우고 허용 목록대로 다시 준다 → 목록에서 뺀 칸은 다음 실행 때 권한이 사라진다
--   아직 없는 표 · 칸(Flyway 전)은 건너뛰고 이름만 알린다. 서버가 표를 만든 뒤 다시 실행하면 채워진다
--   🚨 비밀번호는 이 파일 · 명령줄에 쓰지 않는다 (infra/ai-db/init.sql 과 같은 방식)

\set ON_ERROR_STOP on
\getenv grafana_password GRAFANA_DB_PASSWORD

\if :{?grafana_password}
\else
  \echo 'GRAFANA_DB_PASSWORD 가 없습니다'
  SELECT 1 / 0 AS "GRAFANA_DB_PASSWORD 없음";
\endif

SELECT has_parameter_privilege('log_statement', 'SET')
   AND has_parameter_privilege('log_min_error_statement', 'SET') AS can_hide_log \gset

BEGIN;

\if :can_hide_log
  SET LOCAL log_statement = 'none';
  SET LOCAL log_min_error_statement = 'panic';
\else
  \echo 'ℹ️ 로그 설정을 바꿀 권한이 없어 건너뜁니다 (서버 log_statement 가 none 인지 DB 관리자 확인)'
\endif

SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE', :'grafana_user')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'grafana_user') \gexec

-- 슈퍼유저가 아닌 관리자는 로그인 · 비밀번호만 맞춘다 (infra/ai-db/init.sql 과 같은 이유)
SELECT CASE WHEN (SELECT rolsuper FROM pg_roles WHERE rolname = current_user)
            THEN format('ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD %L', :'grafana_user', :'grafana_password')
            ELSE format('ALTER ROLE %I WITH LOGIN PASSWORD %L', :'grafana_user', :'grafana_password')
       END \gexec

SELECT format('ALTER ROLE %I IN DATABASE %I SET default_transaction_read_only = on', :'grafana_user', current_database()) \gexec
SELECT format('ALTER ROLE %I IN DATABASE %I SET statement_timeout = %L', :'grafana_user', current_database(), '10s') \gexec
SELECT format('ALTER ROLE %I IN DATABASE %I SET search_path = public', :'grafana_user', current_database()) \gexec

-- 이미 접속할 수 있으면 건너뛴다 (infra/ai-db/init.sql 과 같은 이유)
SELECT format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), :'grafana_user')
WHERE NOT has_database_privilege(:'grafana_user', current_database(), 'CONNECT') \gexec
SELECT format('GRANT USAGE ON SCHEMA public TO %I', :'grafana_user') \gexec

-- 지금 있는 권한을 모두 지운다 (표 단위 · 칸 단위)
SELECT format('REVOKE ALL ON ALL TABLES IN SCHEMA public FROM %I', :'grafana_user') \gexec
SELECT DISTINCT format('REVOKE ALL (%I) ON public.%I FROM %I', a.attname, c.relname, :'grafana_user')
FROM pg_class c
JOIN pg_namespace n ON n.oid = c.relnamespace AND n.nspname = 'public'
JOIN pg_attribute a ON a.attrelid = c.oid AND a.attnum > 0 AND NOT a.attisdropped
CROSS JOIN LATERAL aclexplode(a.attacl) acl
WHERE acl.grantee = (SELECT oid FROM pg_roles WHERE rolname = :'grafana_user') \gexec

-- 허용 목록. 상황판(monitoring/grafana/dashboards/nansogong-operations.json)에 칸이 더 필요하면 여기에 추가한다
CREATE TEMP TABLE grafana_allowed (tbl text, col text) ON COMMIT DROP;
INSERT INTO grafana_allowed (tbl, col)
SELECT t.tbl, unnest(t.cols)
FROM (VALUES
  -- owner_name · biz_reg_no · biz_name · address · member_id 는 주지 않는다
  ('store',           ARRAY['store_id', 'name', 'category', 'verify_status', 'onboarding_status', 'created_at']),
  -- external_store_id · external_user_ref · auth_ref · sync_state 는 주지 않는다
  ('integration',     ARRAY['integration_id', 'store_id', 'provider', 'status', 'token_expires_at', 'connected_at',
                            'disconnected_at', 'last_synced_at', 'last_error', 'updated_at']),
  -- request_params · result 는 주지 않는다
  ('ai_job',          ARRAY['ai_job_id', 'store_id', 'job_type', 'status', 'current_step', 'error_code', 'error_msg',
                            'langsmith_trace_id', 'started_at', 'expires_at', 'finished_at', 'created_at', 'updated_at']),
  -- request_body · runtime_context · result_summary · scope_check 는 주지 않는다
  ('execution',       ARRAY['execution_id', 'store_id', 'operation', 'exec_status', 'error_msg', 'langsmith_trace_id',
                            'purchase_order_id', 'coupon_id', 'executed_at', 'last_checked_at', 'resolved_at',
                            'created_at', 'updated_at']),
  -- title · summary · payload · evidence · generation_context 는 주지 않는다
  ('suggestion',      ARRAY['suggestion_id', 'store_id', 'suggestion_type', 'status', 'urgency_level', 'business_date',
                            'created_at', 'updated_at']),
  -- reason · decided_by_member_id 는 주지 않는다
  ('approval',        ARRAY['approval_id', 'store_id', 'suggestion_id', 'decision', 'decided_at']),
  -- raw_payload · 금액은 주지 않는다
  ('sales_order',     ARRAY['sales_order_id', 'store_id', 'ordered_at', 'received_at', 'status']),
  ('shedlock',        ARRAY['name', 'locked_at', 'lock_until'])
) AS t (tbl, cols);

SELECT format('GRANT SELECT (%s) ON public.%I TO %I',
              string_agg(quote_ident(g.col), ', ' ORDER BY g.col), g.tbl, :'grafana_user')
FROM grafana_allowed g
JOIN information_schema.columns c
  ON c.table_schema = 'public' AND c.table_name = g.tbl AND c.column_name = g.col
GROUP BY g.tbl \gexec

-- 없어서 건너뛴 표 · 칸 (Flyway 전이거나 칸 이름이 바뀐 것)
SELECT g.tbl AS "건너뛴 표", string_agg(g.col, ', ') AS "칸"
FROM grafana_allowed g
WHERE NOT EXISTS (SELECT FROM information_schema.columns c
                  WHERE c.table_schema = 'public' AND c.table_name = g.tbl AND c.column_name = g.col)
GROUP BY g.tbl;

COMMIT;

-- 확인: 계정 속성 · 읽을 수 있는 표 수 (비밀번호는 보여 주지 않는다)
SELECT r.rolname AS "계정", r.rolsuper AS "슈퍼유저",
       (SELECT count(DISTINCT table_name) FROM information_schema.column_privileges
        WHERE grantee = r.rolname AND table_schema = 'public') AS "읽는 표 수"
FROM pg_roles r
WHERE r.rolname = :'grafana_user';
