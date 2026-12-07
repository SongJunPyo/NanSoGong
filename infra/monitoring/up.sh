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

COMPOSE=(docker compose -f infra/monitoring/docker-compose.yml)
"${COMPOSE[@]}" up -d
"${COMPOSE[@]}" restart prometheus grafana > /dev/null   # 바뀐 수집 설정 · 알림 규칙을 다시 읽는다 (Grafana 는 알림 프로비저닝을 시작할 때만 읽는다)
"${COMPOSE[@]}" ps
