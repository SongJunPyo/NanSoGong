#!/bin/bash
# 🧠 AI 작업 저장소(Postgres ai 스키마)와 Python 전용 계정을 만든다 (#34 ④, docs/rules/db.md "AI 작업 저장소")
#
#   내 PC (docker compose 의 postgres):
#     bash infra/ai-db/init.sh local
#     → 다음 단계(표 만들기 · 올리기)는 AI 서비스의 배포 명령 python -m app.db.migrate 가 한다 (ai/README.md)
#
#   prod (RDS): 배포 때 CodeDeploy 의 start.sh 가 앱 서버에서 실행한다 (손으로 실행하지 않는다)
#     bash /opt/nansogong/deploy/ai-db/init.sh aws
#     관리자 = nansogong/<env>/db 비밀 (RDS 마스터 계정), 비밀번호 = nansogong/<env> 의 AI_DB_PASSWORD, 주소 = /etc/nansogong/infra.env
#
#   dev (팀 공용 온프레미스 DB): 이 스크립트가 아니라 docker-compose.dev.yml 의 ai-db-init 이 infra/dev/update.sh 때마다 실행한다
#
#   필요한 값 (local: .env)
#     AI_DB_PASSWORD   Python 전용 계정 비밀번호 (필수). 만들기: openssl rand -hex 24
#                      🚨 AI_DATABASE_URL 주소에 그대로 들어가므로 영문 · 숫자만 쓴다 (hex 권장)
#     AI_DB_USER       계정 이름 (기본 ai_app)
#     DB_USER · DB_NAME  관리자 계정 · DB (docker compose 의 postgres 와 같은 값)
#
#   비밀번호는 환경변수로만 넘긴다: SQL 파일 · 명령줄 · 서버 로그에 남지 않는다 (init.sql)
#   여러 번 실행해도 결과가 같다. 비밀번호를 바꾼 뒤 다시 실행하면 새 비밀번호로 맞춘다
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
MODE=${1:?"사용법: $0 local|aws"}

case "$MODE" in
  local)
    cd "$SCRIPT_DIR/../.."                           # docker-compose.yml 이 있는 곳
    [ -f .env ] && set -a && . ./.env && set +a
    : "${AI_DB_PASSWORD:?AI_DB_PASSWORD 가 없습니다. .env 에 넣어 주세요 (.env.example 참고)}"
    export AI_DB_PASSWORD
    AI_USER=${AI_DB_USER:-ai_app}
    DB_LABEL=${DB_NAME:-nansogong}
    # -e AI_DB_PASSWORD: 값 없이 이름만 넘기면 지금 환경의 값을 컨테이너로 넘긴다 (명령줄에 비밀번호가 보이지 않는다)
    docker compose exec -T -e AI_DB_PASSWORD postgres \
      psql -X -q -v ON_ERROR_STOP=1 -v ai_user="$AI_USER" \
           -U "${DB_USER:-dev}" -d "${DB_NAME:-nansogong}" < "$SCRIPT_DIR/init.sql"
    ;;
  aws)
    source /etc/nansogong/infra.env                  # APP_ENV AWS_REGION DB_SECRET_ID DB_URL LOG_GROUP (prod 스택의 User data)
    secret_json() { aws secretsmanager get-secret-value --region "$AWS_REGION" --secret-id "$1" --query SecretString --output text; }
    APP_SECRET=$(secret_json "nansogong/$APP_ENV")
    DB_SECRET=$(secret_json "$DB_SECRET_ID")
    AI_DB_PASSWORD=$(jq -r '.AI_DB_PASSWORD // empty' <<< "$APP_SECRET")
    : "${AI_DB_PASSWORD:?nansogong/$APP_ENV 비밀에 AI_DB_PASSWORD 가 없습니다 (infra/secrets/README.md)}"
    AI_USER=$(jq -r '.AI_DB_USER // "ai_app"' <<< "$APP_SECRET")
    PGUSER=$(jq -r .username <<< "$DB_SECRET")
    PGPASSWORD=$(jq -r .password <<< "$DB_SECRET")
    # DB_URL = jdbc:postgresql://<주소>[:<포트>]/<DB>[?옵션]. 포트가 없으면 5432
    HOSTPORT_DB=${DB_URL#jdbc:postgresql://}; HOSTPORT_DB=${HOSTPORT_DB%%\?*}
    HOSTPORT=${HOSTPORT_DB%%/*}
    PGDATABASE=${HOSTPORT_DB#*/}
    PGHOST=${HOSTPORT%%:*}
    if [ "$HOSTPORT" = "$PGHOST" ]; then PGPORT=5432; else PGPORT=${HOSTPORT#*:}; fi
    PGSSLMODE=require                                # RDS 는 TLS 만 받는다
    DB_LABEL=$PGDATABASE
    export AI_DB_PASSWORD PGUSER PGPASSWORD PGHOST PGPORT PGDATABASE PGSSLMODE
    # 서버에 psql 을 설치하지 않고 postgres 이미지로 실행한다. 값은 이름만 넘긴다
    #   이미지: Docker Hub 가 아니라 AWS 공개 저장소의 공식 이미지 사본 (codedeploy/scripts/pull.sh 가 미리 받는다)
    #   출력은 CodeDeploy 배포 로그와 CloudWatch(앱 로그 그룹의 <호스트>-ai-setup 스트림)에 함께 남는다
    PG_IMAGE=public.ecr.aws/docker/library/postgres:17-alpine
    docker run --rm -i -e PGHOST -e PGPORT -e PGUSER -e PGPASSWORD -e PGDATABASE -e PGSSLMODE -e AI_DB_PASSWORD \
      --log-driver awslogs \
      --log-opt awslogs-region="$AWS_REGION" \
      --log-opt awslogs-group="$LOG_GROUP" \
      --log-opt awslogs-stream="$(hostname)-ai-setup" \
      --log-opt mode=non-blocking \
      "$PG_IMAGE" psql -X -q -v ON_ERROR_STOP=1 -v ai_user="$AI_USER" < "$SCRIPT_DIR/init.sql"
    ;;
  *)
    echo "사용법: $0 local|aws   (dev 는 docker-compose.dev.yml 의 ai-db-init)"; exit 1 ;;
esac

echo "✅ ai 스키마 · $AI_USER 계정 준비 완료 (DB $DB_LABEL)"
