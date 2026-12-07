#!/bin/bash
# 📊 prod: Grafana 운영 현황 상황판 전용 읽기 전용 계정 grafana_ro 를 RDS 에 맞춘다 (init.sql)
#   배포 때 CodeDeploy 의 start.sh 가 앱 서버에서 실행한다 (손으로 실행하지 않는다)
#     bash /opt/nansogong/deploy/grafana-db/init.sh aws
#   관리자 = nansogong/<env>/db 비밀 (RDS 마스터 계정), 계정 · 비밀번호 = nansogong/<env>/grafana-db 비밀 (prod 스택이 자동 생성), 주소 = /etc/nansogong/infra.env
#   grafana-db 비밀이 없으면 (EnableMonitoring=false) 건너뛴다
#
#   dev · 내 PC 는 이 스크립트가 아니라 compose 의 grafana-db-init 이 실행한다
#   비밀번호는 환경변수로만 넘긴다: SQL 파일 · 명령줄 · 서버 로그에 남지 않는다 (init.sql)
#   여러 번 실행해도 결과가 같다. 아직 없는 표 · 칸(Flyway 전)은 건너뛰고, 다음 배포 때 채워진다
set -euo pipefail
SCRIPT_DIR="$(cd "$(dirname "$0")" && pwd)"
MODE=${1:?"사용법: $0 aws   (dev · 내 PC 는 compose 의 grafana-db-init)"}
[ "$MODE" = aws ] || { echo "사용법: $0 aws   (dev · 내 PC 는 compose 의 grafana-db-init)"; exit 1; }

source /etc/nansogong/infra.env                  # APP_ENV AWS_REGION DB_SECRET_ID DB_URL LOG_GROUP (prod 스택의 User data)
GRAFANA_SECRET_ID="nansogong/$APP_ENV/grafana-db"
secret_json() { aws secretsmanager get-secret-value --region "$AWS_REGION" --secret-id "$1" --query SecretString --output text; }

if ! GRAFANA_SECRET=$(secret_json "$GRAFANA_SECRET_ID" 2>&1); then
  if grep -q ResourceNotFoundException <<< "$GRAFANA_SECRET"; then
    echo "ℹ️ 비밀 $GRAFANA_SECRET_ID 가 없어서 grafana_ro 계정을 건너뜁니다 (prod 스택 EnableMonitoring=false)"
    exit 0
  fi
  echo "🚨 비밀 $GRAFANA_SECRET_ID 를 읽지 못했습니다"; echo "$GRAFANA_SECRET" | head -3; exit 1
fi
DB_SECRET=$(secret_json "$DB_SECRET_ID")

GRAFANA_DB_PASSWORD=$(jq -r .password <<< "$GRAFANA_SECRET")
GRAFANA_USER=$(jq -r '.username // "grafana_ro"' <<< "$GRAFANA_SECRET")
PGUSER=$(jq -r .username <<< "$DB_SECRET")
PGPASSWORD=$(jq -r .password <<< "$DB_SECRET")
# DB_URL = jdbc:postgresql://<주소>[:<포트>]/<DB>[?옵션]. 포트가 없으면 5432 (ai-db/init.sh 와 같다)
HOSTPORT_DB=${DB_URL#jdbc:postgresql://}; HOSTPORT_DB=${HOSTPORT_DB%%\?*}
HOSTPORT=${HOSTPORT_DB%%/*}
PGDATABASE=${HOSTPORT_DB#*/}
PGHOST=${HOSTPORT%%:*}
if [ "$HOSTPORT" = "$PGHOST" ]; then PGPORT=5432; else PGPORT=${HOSTPORT#*:}; fi
PGSSLMODE=require                                # RDS 는 TLS 만 받는다
export GRAFANA_DB_PASSWORD PGUSER PGPASSWORD PGHOST PGPORT PGDATABASE PGSSLMODE

# ai-db/init.sh 와 같은 postgres 이미지 (codedeploy/scripts/pull.sh 가 미리 받는다). 값은 이름만 넘긴다
#   출력은 CodeDeploy 배포 로그와 CloudWatch(앱 로그 그룹의 <호스트>-grafana-setup 스트림)에 함께 남는다
PG_IMAGE=public.ecr.aws/docker/library/postgres:17-alpine
docker run --rm -i -e PGHOST -e PGPORT -e PGUSER -e PGPASSWORD -e PGDATABASE -e PGSSLMODE -e GRAFANA_DB_PASSWORD \
  --log-driver awslogs \
  --log-opt awslogs-region="$AWS_REGION" \
  --log-opt awslogs-group="$LOG_GROUP" \
  --log-opt awslogs-stream="$(hostname)-grafana-setup" \
  --log-opt mode=non-blocking \
  "$PG_IMAGE" psql -X -q -v ON_ERROR_STOP=1 -v grafana_user="$GRAFANA_USER" < "$SCRIPT_DIR/init.sql"

echo "✅ $GRAFANA_USER 계정 준비 완료 (DB $PGDATABASE)"
