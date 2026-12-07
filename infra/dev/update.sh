#!/bin/bash
# 🔄 dev EC2 에서 최신 코드 · 이미지로 다시 띄운다 (docker compose + docker-compose.dev.yml)
#   GitHub Actions 가 dev 머지 때 SSM Run Command 로 실행한다. 손으로 실행해도 된다
#
#   ./infra/dev/update.sh                  지금 기록된 이미지 그대로 다시 띄우기 (처음 띄울 때 · 비밀값 바꾼 뒤)
#   ./infra/dev/update.sh api tree-abc123  서버 이미지를 이 태그로 바꾸고 다시 띄우기
#   ./infra/dev/update.sh web tree-def456  화면 이미지를 이 태그로 바꾸고 다시 띄우기
#   ./infra/dev/update.sh ai tree-0a1b2c   AI 서비스 이미지를 이 태그로 바꾸고 다시 띄우기
#
# AI 서비스(ai-api)는 ECR nansogong-ai 에 이미지가 생긴 뒤부터 함께 띄운다
#   (이미지가 아직 없어도 서버 · 화면 배포는 실패하지 않는다)
# AI 워커(ai-worker)는 거기에 더해 비밀 AI_DB_PASSWORD 가 있을 때 띄운다. 워커가 실패해도 서버 · 화면은 그대로 돈다
#
# 하는 일
#   1) git pull: docker-compose*.yml · 목업(mock/mappings) 변경을 받는다
#   2) Secrets Manager 의 nansogong/dev 비밀 → .env (JWT_SECRET · ANTHROPIC_API_KEY 등)
#   3) ECR 로그인 → 기록된 태그의 이미지를 받아 다시 띄운다 (EC2 에서는 빌드하지 않는다)
set -euo pipefail

cd "$(dirname "$0")/../.."
REGION=ap-northeast-2
TAGS_FILE=.deploy-tags                 # 지금 dev 에 떠 있는 이미지 태그 (깃에 올라가지 않는다)
COMPOSE=(docker compose -f docker-compose.yml -f docker-compose.dev.yml)

touch "$TAGS_FILE"
set_tag() {   # API_TAG=... / WEB_TAG=... / AI_TAG=... 한 줄을 바꾼다
  grep -v "^$1=" "$TAGS_FILE" > "$TAGS_FILE.tmp" || true
  echo "$1=$2" >> "$TAGS_FILE.tmp"
  mv "$TAGS_FILE.tmp" "$TAGS_FILE"
}
case "${1:-}" in
  api) set_tag API_TAG "${2:?태그를 넣어 주세요}" ;;
  web) set_tag WEB_TAG "${2:?태그를 넣어 주세요}" ;;
  ai)  set_tag AI_TAG "${2:?태그를 넣어 주세요}" ;;
  "")  ;;
  *)   echo "사용법: $0 [api|web|ai <태그>]"; exit 1 ;;
esac

# 1) 설정 파일 · 목업 최신화
git fetch --quiet origin dev
git checkout --quiet dev
git reset --quiet --hard origin/dev

# 2) .env 만들기: dev 비밀 + ECR 주소 + 이미지 태그
ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
REGISTRY="$ACCOUNT.dkr.ecr.$REGION.amazonaws.com"

# 기록된 태그가 없으면(처음) ECR 에 가장 최근에 올라온 이미지를 쓴다
#   세 번째 값이 optional 이면 이미지가 없어도 멈추지 않고 건너뛴다 (AI 서비스처럼 나중에 생기는 것)
fill_latest() {   # fill_latest API_TAG nansogong-api [optional]
  grep -q "^$1=" "$TAGS_FILE" && return
  local tag
  tag=$(aws ecr describe-images --region "$REGION" --repository-name "$2" \
          --query 'sort_by(imageDetails,&imagePushedAt)[-1].imageTags[?starts_with(@, `tree-`)] | [0]' \
          --output text 2>/dev/null || true)
  if [ -z "$tag" ] || [ "$tag" = "None" ]; then
    if [ "${3:-}" = optional ]; then
      echo "ℹ️ ECR $2 에 이미지가 아직 없어서 건너뜁니다"; return
    fi
    echo "🚨 ECR $2 에 이미지가 없습니다. GitHub Actions 에서 dev 로 backend · frontend 워크플로를 먼저 실행해 주세요"; exit 1
  fi
  set_tag "$1" "$tag"
}
fill_latest API_TAG nansogong-api
fill_latest WEB_TAG nansogong-web
fill_latest AI_TAG  nansogong-ai optional

# AI 이미지가 있을 때만 ai 프로필을 켠다 (docker-compose.yml 의 ai-api 는 profiles: ["ai"])
SERVICES=(app web)
PROFILES=""
if grep -q '^AI_TAG=' "$TAGS_FILE"; then
  SERVICES+=(ai-api)
  PROFILES=ai
fi

SECRET=$(aws secretsmanager get-secret-value --region "$REGION" --secret-id nansogong/dev --query SecretString --output text)

# AI 워커는 AI 이미지 + 비밀 AI_DB_PASSWORD 가 있을 때 켠다 (ai-worker 프로필: ai-db-init → ai-migrate → ai-worker)
#   AI_DB_PASSWORD 가 있는데 워커가 쓰는 다른 키가 빠졌으면 켜지 않고 실패로 알린다 (켜 봐야 바로 끝나고 재시작만 반복한다)
#   작업 저장소는 서버와 같은 온프레미스 DB 의 ai 스키마. 주소는 DB_URL(jdbc:postgresql://<주소>[:<포트>]/<DB>[?옵션])에서 뽑는다
WORKER=""
WORKER_FAILED=""
AI_DB_ENV=""
secret_has() { [ -n "$(jq -r --arg k "$1" '.[$k] // empty' <<< "$SECRET")" ]; }
AI_DB_PASSWORD=$(jq -r '.AI_DB_PASSWORD // empty' <<< "$SECRET")
if [ "$PROFILES" = ai ] && [ -n "$AI_DB_PASSWORD" ]; then
  # 워커 필수 값 (ai/app/worker.py missing_settings) + Spring → AI 호출 토큰. 저장소 주소 · Spring 주소는 이 스크립트 · compose 가 넣는다
  REQUIRED=(INTERNAL_API_TOKEN AI_SERVICE_TOKEN)
  if [ "$(jq -r '.AI_PROVIDER // "anthropic"' <<< "$SECRET")" = openai ]; then
    REQUIRED+=(OPENAI_API_KEY OPENAI_MODEL)
  else
    REQUIRED+=(ANTHROPIC_API_KEY)
  fi
  if [ "$(jq -r '.LANGSMITH_TRACING // "false"' <<< "$SECRET")" = true ]; then REQUIRED+=(LANGSMITH_API_KEY); fi
  MISSING=()
  for k in "${REQUIRED[@]}"; do secret_has "$k" || MISSING+=("$k"); done
  if [ ${#MISSING[@]} -gt 0 ]; then
    WORKER_FAILED=yes
    echo "🚨 비밀 nansogong/dev 에 ${MISSING[*]} 가 없어서 AI 워커를 띄우지 않습니다 (infra/secrets/README.md)"
  else
    WORKER=yes
  fi
fi
if [ -n "$WORKER" ]; then
  DB_URL=$(jq -r '.DB_URL // empty' <<< "$SECRET")
  HOSTPORT_DB=${DB_URL#jdbc:postgresql://}; HOSTPORT_DB=${HOSTPORT_DB%%\?*}
  HOSTPORT=${HOSTPORT_DB%%/*}
  AI_DB_NAME=${HOSTPORT_DB#*/}
  AI_DB_HOST=${HOSTPORT%%:*}
  if [ "$HOSTPORT" = "$AI_DB_HOST" ]; then AI_DB_PORT=5432; else AI_DB_PORT=${HOSTPORT#*:}; fi   # 포트가 없으면 5432
  AI_DB_USER=$(jq -r '.AI_DB_USER // "ai_app"' <<< "$SECRET")
  AI_DB_ENV=$(printf 'AI_DB_HOST=%s\nAI_DB_PORT=%s\nAI_DB_NAME=%s\nAI_DB_USER=%s\nAI_DATABASE_URL=postgresql://%s:%s@%s:%s/%s' \
    "$AI_DB_HOST" "$AI_DB_PORT" "$AI_DB_NAME" "$AI_DB_USER" \
    "$AI_DB_USER" "$AI_DB_PASSWORD" "$AI_DB_HOST" "$AI_DB_PORT" "$AI_DB_NAME")
elif [ "$PROFILES" = ai ] && [ -z "$AI_DB_PASSWORD" ]; then
  echo "ℹ️ 비밀 nansogong/dev 에 AI_DB_PASSWORD 가 없어서 AI 워커는 띄우지 않습니다 (infra/secrets/README.md)"
fi

# Grafana 운영 현황 상황판의 업무 DB 주소 (서버와 같은 온프레미스 DB, DB_URL 에서 뽑는다)
#   읽기 전용 계정 grafana_ro 는 compose 의 grafana-db-init 이 만든다. 비밀 GRAFANA_DB_PASSWORD 가 없으면 건너뛰고 업무 DB 패널만 비어 보인다
GRAFANA_DB_URL=$(jq -r '.DB_URL // empty' <<< "$SECRET")
GRAFANA_HOSTPORT_DB=${GRAFANA_DB_URL#jdbc:postgresql://}; GRAFANA_HOSTPORT_DB=${GRAFANA_HOSTPORT_DB%%\?*}
GRAFANA_HOSTPORT=${GRAFANA_HOSTPORT_DB%%/*}
GRAFANA_DB_HOST=${GRAFANA_HOSTPORT%%:*}
if [ "$GRAFANA_HOSTPORT" = "$GRAFANA_DB_HOST" ]; then GRAFANA_DB_PORT=5432; else GRAFANA_DB_PORT=${GRAFANA_HOSTPORT#*:}; fi
GRAFANA_DB_ENV=$(printf 'GRAFANA_DB_HOST=%s\nGRAFANA_DB_PORT=%s\nGRAFANA_DB_NAME=%s' \
  "$GRAFANA_DB_HOST" "$GRAFANA_DB_PORT" "${GRAFANA_HOSTPORT_DB#*/}")
secret_has GRAFANA_DB_PASSWORD || echo "ℹ️ 비밀 nansogong/dev 에 GRAFANA_DB_PASSWORD 가 없어서 운영 현황 상황판의 업무 DB 패널은 비어 보입니다 (infra/secrets/README.md)"
secret_has SLACK_WEBHOOK_URL || echo "ℹ️ 비밀 nansogong/dev 에 SLACK_WEBHOOK_URL 이 없어서 슬랙 알림을 보내지 않습니다 (infra/README.md 슬랙 알림)"

{
  jq -r 'to_entries[] | "\(.key)=\(.value)"' <<< "$SECRET"
  if [ -n "$AI_DB_ENV" ]; then echo "$AI_DB_ENV"; fi     # 비밀 다음에 쓴다 → 같은 키가 있으면 이 값이 이긴다
  echo "$GRAFANA_DB_ENV"
  echo "ECR_REGISTRY=$REGISTRY"
  # EC2 에서 손으로 docker compose ps · logs 를 칠 때도 같은 구성이 보이게
  if [ -n "$WORKER" ]; then echo "COMPOSE_PROFILES=ai,ai-worker"; else echo "COMPOSE_PROFILES=$PROFILES"; fi
  cat "$TAGS_FILE"
} > .env.tmp
chmod 600 .env.tmp && mv .env.tmp .env

# 3) 이미지 받기 → 다시 띄우기 (바뀐 컨테이너만 교체된다)
#    서버 · 화면 · AI API 를 먼저 띄운다. 꺼진 프로필(ai-worker)의 컨테이너는 --remove-orphans 가 지우지 않는다
aws ecr get-login-password --region "$REGION" | docker login --username AWS --password-stdin "$REGISTRY" > /dev/null
export COMPOSE_PROFILES="$PROFILES"
"${COMPOSE[@]}" pull --quiet "${SERVICES[@]}"
"${COMPOSE[@]}" up -d --no-build --remove-orphans
"${COMPOSE[@]}" restart prometheus grafana > /dev/null     # git 으로 바뀐 수집 설정 · 알림 규칙을 다시 읽는다 (Grafana 는 시작할 때만 읽는다)

# 4) AI 워커: 실패해도 서버 · 화면은 그대로 둔다 (Python 장애가 일반 업무를 막지 않는다)
#    AI 이미지를 배포할 때(update.sh ai <태그>)만 워커 실패를 배포 실패로 알린다
#    up 이 성공해도 워커가 곧바로 끝나고 재시작을 반복할 수 있다 → 30초 동안 지켜보고 판단한다 (prod 의 validate.sh 와 같은 기준)
worker_stable() {
  local id state restarts
  for _ in $(seq 1 6); do
    sleep 5
    id=$("${COMPOSE[@]}" ps -q ai-worker)
    [ -n "$id" ] || return 1
    state=$(docker inspect -f '{{.State.Status}}' "$id")
    restarts=$(docker inspect -f '{{.RestartCount}}' "$id")
    if [ "$state" != running ] || [ "$restarts" -ge 1 ]; then
      echo "🚨 AI 워커가 안정적으로 떠 있지 않습니다 (상태 $state, 재시작 ${restarts}번). 마지막 로그:"
      docker logs --tail 20 "$id" 2>&1 || true
      return 1
    fi
  done
}
if [ -n "$WORKER" ]; then
  export COMPOSE_PROFILES=ai,ai-worker
  if ! { "${COMPOSE[@]}" pull --quiet ai-db-init ai-migrate ai-worker \
         && "${COMPOSE[@]}" up -d --no-build ai-worker \
         && worker_stable; }; then
    WORKER_FAILED=yes
    echo "🚨 AI 워커를 띄우지 못했습니다. 원인: docker compose logs ai-db-init ai-migrate ai-worker (CloudWatch /nansogong/dev 의 ai-setup · ai-worker 스트림)"
  fi
fi
docker image prune -f > /dev/null

"${COMPOSE[@]}" ps
if [ -n "$WORKER_FAILED" ] && [ "${1:-}" = ai ]; then
  exit 1
fi
echo "✅ dev 갱신 완료 ($(tr '\n' ' ' < "$TAGS_FILE"))"
