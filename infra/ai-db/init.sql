-- 🧠 AI 작업 저장소(ai 스키마)와 Python 전용 계정 (#34 ④, docs/rules/db.md "AI 작업 저장소")
--   관리자 계정(슈퍼유저 또는 CREATEROLE 이 있는 계정: RDS 마스터 · dev DB_USER)으로 실행한다. 직접 실행하지 않는다
--   실행하는 곳: 내 PC infra/ai-db/init.sh local · compose ai-db-init, dev compose ai-db-init, prod infra/ai-db/init.sh aws
--   psql 변수: ai_user (계정 이름, init.sh 가 -v 로 넘긴다) · ai_password (환경변수 AI_DB_PASSWORD 를 \getenv 로 읽는다)
--
--   만드는 것
--     - 계정: 로그인만 되는 일반 계정 (슈퍼유저 · 계정 생성 · DB 생성 권한 없음)
--     - ai 스키마: 소유자 = 이 계정. 표(작업 등록부 · 체크포인트)는 Python 배포 명령 python -m app.db.migrate 가 만든다
--     - 기본 search_path = ai
--   주지 않는 것: 업무 표(public 스키마) 권한. 업무 데이터는 Spring 내부 API 로만 읽고 쓴다
--   Flyway 는 ai 스키마를 다루지 않는다 (Spring 계정이 스키마 소유자가 되지 않게)
--
--   여러 번 실행해도 결과가 같다. 계정 · 스키마가 있으면 비밀번호 · 소유자 · 설정만 다시 맞춘다
--   🚨 비밀번호는 이 파일 · 명령줄에 쓰지 않는다. 비밀번호를 넣는 문장은 서버 로그에도 남지 않게 한다 (아래 SET)

\set ON_ERROR_STOP on
\getenv ai_password AI_DB_PASSWORD

-- 비밀번호가 없으면 아무것도 바꾸지 않고 멈춘다 (init.sh 가 먼저 확인하지만 한 번 더)
\if :{?ai_password}
\else
  \echo 'AI_DB_PASSWORD 가 없습니다'
  SELECT 1 / 0 AS "AI_DB_PASSWORD 없음";
\endif

-- 로그 설정 두 개는 슈퍼유저(또는 SET 권한을 받은 계정)만 바꿀 수 있다
--   RDS 마스터 · dev DB_USER 처럼 슈퍼유저가 아닌 관리자는 권한이 없으면 건너뛴다 (SET 에서 실패하지 않게)
--   🚨 건너뛰면 서버 설정 log_statement 가 ddl · mod · all 일 때 아래 ALTER ROLE ... PASSWORD 가 서버 로그에 남을 수 있다
--      → DB 관리자가 log_statement = none 인지 확인한다 (RDS 기본 파라미터 그룹은 none)
SELECT has_parameter_privilege('log_statement', 'SET')
   AND has_parameter_privilege('log_min_error_statement', 'SET') AS can_hide_log \gset

BEGIN;

\if :can_hide_log
  -- 이 트랜잭션 안에서는 문장을 서버 로그에 쓰지 않는다 (ALTER ROLE ... PASSWORD 가 평문으로 남지 않게)
  SET LOCAL log_statement = 'none';
  SET LOCAL log_min_error_statement = 'panic';
\else
  \echo 'ℹ️ 로그 설정을 바꿀 권한이 없어 건너뜁니다 (서버 log_statement 가 none 인지 DB 관리자 확인)'
\endif

SELECT format('CREATE ROLE %I LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE', :'ai_user')
WHERE NOT EXISTS (SELECT FROM pg_roles WHERE rolname = :'ai_user') \gexec

-- SUPERUSER · CREATEDB · CREATEROLE 속성은 슈퍼유저만 바꿀 수 있다 (PostgreSQL 16 이상은 NOSUPERUSER 를 적기만 해도 거절)
--   슈퍼유저가 아닌 관리자는 로그인 · 비밀번호만 맞춘다. 그런 관리자는 슈퍼유저 계정을 만들 수 없고, 위 CREATE ROLE 이 세 속성을 끈 채로 만든다
--   🚨 슈퍼유저가 아닌 관리자는 자기가 만든 계정(ADMIN 권한)만 바꿀 수 있다. 다른 관리자가 먼저 만든 계정이면 여기서 멈춘다
SELECT CASE WHEN (SELECT rolsuper FROM pg_roles WHERE rolname = current_user)
            THEN format('ALTER ROLE %I WITH LOGIN NOSUPERUSER NOCREATEDB NOCREATEROLE PASSWORD %L', :'ai_user', :'ai_password')
            ELSE format('ALTER ROLE %I WITH LOGIN PASSWORD %L', :'ai_user', :'ai_password')
       END \gexec

-- 슈퍼유저가 아닌 관리자(RDS 마스터 계정 등)는 계정을 만들 수 있어도 그 계정을 스키마 소유자로 지정하려면 SET 권한이 있어야 한다
--   PostgreSQL 16 이상: 계정을 만든 관리자는 ADMIN 권한을 받으므로 자기 자신에게 멤버십을 줄 수 있다. 슈퍼유저는 건너뛴다
--   INHERIT FALSE: 관리자가 ai 계정의 권한을 물려받지 않는다. dev 의 DB_USER · prod 의 RDS 마스터는 Spring 도 쓰는 계정이라,
--   물려받으면 Spring 이 ai 스키마 표를 바로 읽고 바꿀 수 있게 된다 (docs/rules/db.md: ai 스키마는 Python 계정만 쓴다)
--   SET TRUE: 스키마 소유자 지정에만 쓴다. 다시 실행하면 "이미 멤버" 안내만 나오고 결과는 같다
SELECT format('GRANT %I TO CURRENT_USER WITH INHERIT FALSE, SET TRUE', :'ai_user')
WHERE NOT (SELECT rolsuper FROM pg_roles WHERE rolname = current_user) \gexec

SELECT format('CREATE SCHEMA IF NOT EXISTS ai AUTHORIZATION %I', :'ai_user') \gexec
SELECT format('ALTER SCHEMA ai OWNER TO %I', :'ai_user') \gexec

-- 이미 접속할 수 있으면(PUBLIC 기본 권한 포함) 건너뛴다. 다시 실행할 때 pg_database 행을 고치지 않아서
--   같은 DB 에 동시에 GRANT 하는 grafana-db-init 과 부딪치지 않는다 (tuple concurrently updated)
SELECT format('GRANT CONNECT ON DATABASE %I TO %I', current_database(), :'ai_user')
WHERE NOT has_database_privilege(:'ai_user', current_database(), 'CONNECT') \gexec
SELECT format('ALTER ROLE %I IN DATABASE %I SET search_path = ai', :'ai_user', current_database()) \gexec

COMMIT;

-- 확인: 계정 속성 · 스키마 소유자 (비밀번호는 보여 주지 않는다)
SELECT r.rolname AS "계정", r.rolsuper AS "슈퍼유저", n.nspname AS "스키마",
       pg_get_userbyid(n.nspowner) AS "스키마 소유자"
FROM pg_roles r LEFT JOIN pg_namespace n ON n.nspname = 'ai'
WHERE r.rolname = :'ai_user';
