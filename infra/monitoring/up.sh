#!/bin/bash
# 🔄 prod 모니터링 EC2: 최신 설정을 받고 Prometheus · Grafana 를 다시 띄운다 (root 로 실행)
#   sudo bash /opt/nansogong/infra/monitoring/up.sh [prod]
set -euo pipefail
cd "$(dirname "$0")/../.."
APP_ENV=${1:-prod}
REGION=ap-northeast-2

git pull --quiet --ff-only
GRAFANA_ADMIN_PASSWORD=$(aws secretsmanager get-secret-value --region "$REGION" \
    --secret-id "nansogong/$APP_ENV/monitoring" --query SecretString --output text | jq -r '.GRAFANA_ADMIN_PASSWORD // empty')
: "${GRAFANA_ADMIN_PASSWORD:?nansogong/$APP_ENV/monitoring 비밀에 GRAFANA_ADMIN_PASSWORD 가 없습니다}"
export GRAFANA_ADMIN_PASSWORD

COMPOSE=(docker compose -f infra/monitoring/docker-compose.yml)
"${COMPOSE[@]}" up -d
"${COMPOSE[@]}" restart prometheus > /dev/null
"${COMPOSE[@]}" ps
