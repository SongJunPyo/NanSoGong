#!/bin/bash
# ApplicationStart: 환경변수 파일을 만들고 서버 · AI 컨테이너를 띄운다
#   /etc/nansogong/app.env  =  nansogong/<env> 비밀 (API 키 · JWT 등, 콘솔에서 넣는다: infra/secrets/README.md)
#                            + nansogong/<env>/db 비밀 (DB 계정, prod 스택이 자동 생성)
#                            + /etc/nansogong/infra.env (DB · Redis 주소, prod 스택의 User data)
#                            + SPRING_PROFILES_ACTIVE=aws,<env> · AI_SERVICE_URL
#   /etc/nansogong/ai.env   =  AI 컨테이너가 쓰는 키만 (JWT · DB 관리자 계정 같은 다른 비밀은 넘기지 않는다)
#                            + AI_DATABASE_URL (RDS 의 ai 스키마 전용 계정 ai_app) · SPRING_BASE_URL
#   비밀값을 바꿨으면 배포를 다시 하면 반영된다 (Actions 의 deploy-prod 를 Run workflow, force)
#
#   컨테이너 3개가 도커 네트워크 nansogong 안에서 이름으로 서로 부른다 (AI 포트는 서버 밖으로 열지 않는다)
#     nansogong-api (8080, ALB 가 부른다) ──→ nansogong-ai-api:8000      (작업 접수 · 조회, X-Internal-Token = AI_SERVICE_TOKEN)
#     nansogong-ai-worker ──────────────────→ nansogong-api:8080/internal (계산 · 검증 · 결과 보고, X-Internal-Token = INTERNAL_API_TOKEN)
#   AI 작업 저장소(ai 스키마)는 서버마다 띄우는 워커가 함께 쓴다. 선점 · 기한으로 한 작업을 한 워커만 처리한다 (docs/rules/db.md)
set -euo pipefail
DEPLOY_DIR=/opt/nansogong/deploy
source "$DEPLOY_DIR/image.env"                # API_IMAGE AI_IMAGE
source /etc/nansogong/infra.env               # APP_ENV AWS_REGION DB_SECRET_ID DB_URL REDIS_HOST REDIS_SSL LOG_GROUP

NETWORK=nansogong
ENV_FILE=/etc/nansogong/app.env
AI_ENV_FILE=/etc/nansogong/ai.env
secret_json() { aws secretsmanager get-secret-value --region "$AWS_REGION" --secret-id "$1" --query SecretString --output text; }
APP_SECRET=$(secret_json "nansogong/$APP_ENV")

{
  jq -r 'to_entries[] | "\(.key)=\(.value)"' <<< "$APP_SECRET"
  secret_json "$DB_SECRET_ID" | jq -r '"DB_USER=\(.username)", "DB_PASSWORD=\(.password)"'
  grep -E '^(DB_URL|REDIS_HOST|REDIS_SSL)=' /etc/nansogong/infra.env    # 인프라 값이 마지막 → 같은 키가 있으면 이 값이 이긴다
  echo "SPRING_PROFILES_ACTIVE=aws,$APP_ENV"
  echo "AI_SERVICE_URL=http://nansogong-ai-api:8000"
} > "$ENV_FILE.tmp"
chmod 600 "$ENV_FILE.tmp" && mv "$ENV_FILE.tmp" "$ENV_FILE"

# AI 작업 저장소 주소: 서버와 같은 RDS 의 ai 스키마 (DB_URL = jdbc:postgresql://<주소>:<포트>/<DB>)
AI_DB_PASSWORD=$(jq -r '.AI_DB_PASSWORD // empty' <<< "$APP_SECRET")
: "${AI_DB_PASSWORD:?nansogong/$APP_ENV 비밀에 AI_DB_PASSWORD 가 없습니다 (infra/secrets/README.md)}"
AI_DB_USER=$(jq -r '.AI_DB_USER // "ai_app"' <<< "$APP_SECRET")
HOSTPORT_DB=${DB_URL#jdbc:postgresql://}; HOSTPORT_DB=${HOSTPORT_DB%%\?*}
{
  # 워커 · API 서버가 읽는 키만 골라서 넘긴다 (ai/README.md 환경변수 표)
  jq -r 'to_entries[]
         | select(.key | IN("AI_SERVICE_TOKEN", "INTERNAL_API_TOKEN", "ANTHROPIC_API_KEY", "AI_MODEL",
                            "LANGSMITH_TRACING", "LANGSMITH_API_KEY", "LANGSMITH_PROJECT",
                            "EXECUTOR_BASE_URL"))
         | "\(.key)=\(.value)"' <<< "$APP_SECRET"
  jq -e 'has("LANGSMITH_PROJECT")' <<< "$APP_SECRET" > /dev/null || echo "LANGSMITH_PROJECT=nansogong-$APP_ENV"
  echo "AI_DATABASE_URL=postgresql://$AI_DB_USER:$AI_DB_PASSWORD@$HOSTPORT_DB?sslmode=require"
  echo "SPRING_BASE_URL=http://nansogong-api:8080"
} > "$AI_ENV_FILE.tmp"
chmod 600 "$AI_ENV_FILE.tmp" && mv "$AI_ENV_FILE.tmp" "$AI_ENV_FILE"

# 롤백 · 수동 실행으로 남은 컨테이너가 있으면 지운다 (ApplicationStop 은 직전 버전의 stop.sh 라 새 컨테이너를 모를 수 있다)
docker rm -f nansogong-api nansogong-ai-api nansogong-ai-worker > /dev/null 2>&1 || true
docker network inspect "$NETWORK" > /dev/null 2>&1 || docker network create "$NETWORK" > /dev/null

# 로그: 같은 로그 그룹, 서버마다 스트림 <호스트> · <호스트>-ai-api · <호스트>-ai-worker
log_opts() {
  echo --log-driver awslogs \
       --log-opt awslogs-region="$AWS_REGION" \
       --log-opt awslogs-group="$LOG_GROUP" \
       --log-opt awslogs-stream="$1" \
       --log-opt mode=non-blocking \
       --log-opt max-buffer-size=4m
}

# 1) 서버
# shellcheck disable=SC2046
docker run -d --name nansogong-api --restart always \
  --network "$NETWORK" \
  -p 8080:8080 \
  --env-file "$ENV_FILE" \
  $(log_opts "$(hostname)") \
  --log-opt awslogs-multiline-pattern='^\d{4}-\d{2}-\d{2}' \
  "$API_IMAGE" > /dev/null

# 2) AI 작업 저장소: ai 스키마 · ai_app 계정 (여러 번 해도 결과가 같다) → 표 만들기 · 올리기
#    실패하면 여기서 멈춘다 → 배포 실패 → 자동 롤백
bash "$DEPLOY_DIR/ai-db/init.sh" aws
# shellcheck disable=SC2046
docker run --rm --env-file "$AI_ENV_FILE" $(log_opts "$(hostname)-ai-setup") "$AI_IMAGE" python -m app.db.migrate

# 3) AI API 서버 · 워커. 메모리: t4g.small(2GB) 를 서버(JVM) · 운영체제와 나눠 쓴다
#    워커만 9101 (지표 /metrics 만 응답) 을 서버에 연다. 보안 그룹이 모니터링 서버만 받는다 (prod.yml AppFromMonitoringAiWorkerIngress)
#    API 서버(8000)는 작업 API 가 같이 열리므로 열지 않는다 (ai/README.md 공개 여부)
# shellcheck disable=SC2046
docker run -d --name nansogong-ai-api --restart always \
  --network "$NETWORK" \
  --env-file "$AI_ENV_FILE" \
  --memory 256m \
  $(log_opts "$(hostname)-ai-api") \
  "$AI_IMAGE" > /dev/null
# shellcheck disable=SC2046
docker run -d --name nansogong-ai-worker --restart always \
  --network "$NETWORK" \
  -p 9101:9101 \
  --env-file "$AI_ENV_FILE" \
  --memory 384m \
  --no-healthcheck \
  $(log_opts "$(hostname)-ai-worker") \
  "$AI_IMAGE" python -m app.worker > /dev/null

# 4) Grafana 상황판 읽기 전용 계정 grafana_ro (모니터링 서버가 있을 때만, 여러 번 해도 결과가 같다)
#    서버가 Flyway 로 표를 만드는 중이면 그 표는 건너뛰고 다음 배포 때 채운다
#    상황판용이라 실패해도 배포는 계속한다 (원인: CloudWatch 의 <호스트>-grafana-setup 스트림)
bash "$DEPLOY_DIR/grafana-db/init.sh" aws || echo "⚠️ grafana_ro 계정을 맞추지 못했습니다. 운영 현황 상황판의 업무 DB 패널만 비어 보입니다"

# 이전 버전 이미지 정리 (디스크)
docker image prune -af --filter "until=72h" > /dev/null || true
