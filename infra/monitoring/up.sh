#!/bin/bash
# 🔄 prod 모니터링 EC2: 최신 설정을 받고 Prometheus · Grafana 를 다시 띄운다 (root 로 실행)
#   sudo bash /opt/nansogong/infra/monitoring/up.sh [prod]
set -euo pipefail
cd "$(dirname "$0")/../.."
APP_ENV=${1:-prod}
REGION=ap-northeast-2

git pull --quiet --ff-only
SECRET=$(aws secretsmanager get-secret-value --region "$REGION" \
    --secret-id "nansogong/$APP_ENV/monitoring" --query SecretString --output text)
GRAFANA_ADMIN_PASSWORD=$(jq -r '.GRAFANA_ADMIN_PASSWORD // empty' <<< "$SECRET")
: "${GRAFANA_ADMIN_PASSWORD:?nansogong/$APP_ENV/monitoring 비밀에 GRAFANA_ADMIN_PASSWORD 가 없습니다}"
# 슬랙 알림 Webhook (선택). 없으면 알림은 Grafana 화면에만 보인다
SLACK_WEBHOOK_URL=$(jq -r '.SLACK_WEBHOOK_URL // empty' <<< "$SECRET")
[ -n "$SLACK_WEBHOOK_URL" ] || echo "ℹ️ 비밀 nansogong/$APP_ENV/monitoring 에 SLACK_WEBHOOK_URL 이 없어서 슬랙 알림을 보내지 않습니다 (infra/README.md 슬랙 알림)"
export GRAFANA_ADMIN_PASSWORD SLACK_WEBHOOK_URL

# 운영 현황 상황판의 업무 DB (읽기 전용 계정 grafana_ro, prod 스택이 만든 비밀). 없으면 업무 DB 패널만 비어 보인다
#   계정 · 권한은 앱 서버 배포 때 infra/grafana-db/init.sh 가 맞춘다 → 첫 배포 전에는 로그인이 실패한다
if GRAFANA_DB_SECRET=$(aws secretsmanager get-secret-value --region "$REGION" \
     --secret-id "nansogong/$APP_ENV/grafana-db" --query SecretString --output text 2> /dev/null); then
  GRAFANA_DB_HOST=$(jq -r .host <<< "$GRAFANA_DB_SECRET")
  GRAFANA_DB_PORT=$(jq -r '.port // "5432"' <<< "$GRAFANA_DB_SECRET")
  GRAFANA_DB_NAME=$(jq -r '.dbname // "nansogong"' <<< "$GRAFANA_DB_SECRET")
  GRAFANA_DB_USER=$(jq -r '.username // "grafana_ro"' <<< "$GRAFANA_DB_SECRET")
  GRAFANA_DB_PASSWORD=$(jq -r .password <<< "$GRAFANA_DB_SECRET")
  export GRAFANA_DB_HOST GRAFANA_DB_PORT GRAFANA_DB_NAME GRAFANA_DB_USER GRAFANA_DB_PASSWORD
else
  echo "ℹ️ 비밀 nansogong/$APP_ENV/grafana-db 를 읽지 못해서 운영 현황 상황판의 업무 DB 패널은 비어 보입니다 (prod 스택 업데이트 필요, infra/README.md 운영 현황 상황판)"
fi

COMPOSE=(docker compose -f infra/monitoring/docker-compose.yml)
"${COMPOSE[@]}" up -d
"${COMPOSE[@]}" restart prometheus grafana > /dev/null   # 바뀐 수집 설정 · 알림 규칙을 다시 읽는다 (Grafana 는 알림 프로비저닝을 시작할 때만 읽는다)
"${COMPOSE[@]}" ps
