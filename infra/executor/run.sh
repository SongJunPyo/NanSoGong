#!/bin/bash
# 🌐 브라우저 실행기 컨테이너를 (다시) 띄운다 — 실행기 EC2 에서 root 로 실행 (#467)
#   bash run.sh <이미지 태그>
#   dev : Actions(ai.yml) 가 infra/executor/run-remote.sh 로 SSM 원격 실행
#   prod: CodeDeploy(infra/executor/codedeploy/appspec.yml) 의 ApplicationStart
#
#   설정은 스택이 만든 /etc/nansogong/infra.env 에서 읽는다 (비밀값 없음)
#     AWS_REGION · LOG_GROUP · EXECUTOR_PORT · SPRING_BASE_URL · SAEBYEOK_MALL_BASE_URL · HANBAGUNI_MALL_BASE_URL
#   compose 에만 있던 설정을 docker run 옵션으로 옮긴다 (ai/README.md 브라우저 실행기, PR #555)
#     --init (Chromium 하위 프로세스 정리) · --shm-size=1g (Chromium 공유 메모리) · --stop-timeout 40 (처리 중인 명령 · 결과 보고를 30초 기다림)
#   🚨 컨테이너를 --network host 로 띄우지 않는다 (IMDS hop limit 1 이 소용없어진다)
#   같은 이미지 + 같은 실행 설정(이 파일 · infra.env)으로 떠 있고 /health 가 UP 이면 아무것도 하지 않는다
#     (--restart always 라 시작하자마자 죽는 컨테이너도 Running 으로 보인다 → /health 까지 본다)
#     → 실행기와 상관없는 배포가 진행 중인 주문의 브라우저를 끄지 않는다
set -euo pipefail
TAG=${1:?"사용법: $0 <이미지 태그>"}
NAME=nansogong-executor
ENV_FILE=/etc/nansogong/infra.env

set -a; . "$ENV_FILE"; set +a
: "${AWS_REGION:?}" "${LOG_GROUP:?}" "${SPRING_BASE_URL:?infra.env 에 SPRING_BASE_URL 이 없습니다}"
PORT=${EXECUTOR_PORT:-10000}

ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
REGISTRY="$ACCOUNT.dkr.ecr.$AWS_REGION.amazonaws.com"
IMAGE="$REGISTRY/nansogong-executor:$TAG"
SPEC=$(cat "$0" "$ENV_FILE" | sha1sum | cut -c1-12)     # 실행 옵션이나 설정이 바뀌면 다시 띄운다
health_up() { curl -fsS --max-time 3 "http://127.0.0.1:$PORT/health" 2>/dev/null | grep -q '"UP"'; }

if [ "$(docker inspect -f '{{.Config.Image}} {{index .Config.Labels "nansogong.spec"}} {{.State.Running}}' "$NAME" 2>/dev/null || true)" = "$IMAGE $SPEC true" ] && health_up; then
  echo "이미 $TAG 가 같은 설정으로 떠 있고 /health 도 UP 입니다 → 그대로 둡니다"
  exit 0
fi

aws ecr get-login-password --region "$AWS_REGION" | docker login --username AWS --password-stdin "$REGISTRY" > /dev/null
docker pull -q "$IMAGE"                       # 받기를 먼저 끝내서 브라우저가 꺼져 있는 시간을 줄인다

if docker inspect "$NAME" > /dev/null 2>&1; then
  echo "지금 실행기를 끕니다 (처리 중인 명령은 최대 40초 기다림)"
  docker stop -t 40 "$NAME" > /dev/null || true
  docker rm "$NAME" > /dev/null
fi

docker run -d --name "$NAME" --restart always --label nansogong.spec="$SPEC" \
  --init --shm-size=1g --stop-timeout 40 \
  -p "$PORT:$PORT" \
  -e EXECUTOR_PORT="$PORT" \
  -e SPRING_BASE_URL \
  -e SAEBYEOK_MALL_BASE_URL \
  -e HANBAGUNI_MALL_BASE_URL \
  --log-driver awslogs \
  --log-opt awslogs-region="$AWS_REGION" \
  --log-opt awslogs-group="$LOG_GROUP" \
  --log-opt awslogs-stream="$(hostname)-executor" \
  "$IMAGE" > /dev/null

# /health 가 UP 이 될 때까지 (최대 2분). 실패하면 로그를 보여 주고 실패한다
for i in $(seq 1 24); do
  if health_up; then
    echo "✅ 실행기 $TAG 실행 중 (포트 $PORT)"
    docker image prune -af --filter "until=168h" > /dev/null || true   # 일주일 지난 옛 이미지 정리 (디스크 20GB)
    exit 0
  fi
  sleep 5
done
echo "🚨 실행기가 2분 안에 /health 에 답하지 않았습니다. 로그 (CloudWatch $LOG_GROUP 에도 있다):"
docker logs --tail 50 "$NAME" 2>&1 || true
exit 1
