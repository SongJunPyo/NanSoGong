#!/bin/bash
# AfterInstall: 이번에 배포할 이미지(image.env 의 API_IMAGE · AI_IMAGE)를 ECR 에서 받는다
#   + AI 작업 저장소 준비용 postgres 이미지 (start.sh → ai-db/init.sh aws)
#   서버 · AI 이미지가 없으면 여기서 실패 → 배포 실패 → 직전 버전으로 자동 롤백
set -euo pipefail
source /opt/nansogong/deploy/image.env        # API_IMAGE=<계정>.dkr.ecr.<리전>.amazonaws.com/nansogong-api:tree-xxxx, AI_IMAGE=.../nansogong-ai:tree-yyyy
source /etc/nansogong/infra.env               # AWS_REGION (EC2 User data 가 작성)

# postgres 는 Docker Hub 가 아니라 AWS 공개 저장소(ECR Public)의 공식 이미지 사본에서 받는다 (Docker Hub 장애 · 다운로드 횟수 제한에 묶이지 않게)
#   ai-db/init.sh 와 같은 이름을 쓴다
PG_IMAGE=public.ecr.aws/docker/library/postgres:17-alpine

REGISTRY=${API_IMAGE%%/*}
aws ecr get-login-password --region "$AWS_REGION" | docker login --username AWS --password-stdin "$REGISTRY" > /dev/null
for IMAGE in "$API_IMAGE" "$AI_IMAGE"; do
  docker pull --quiet "$IMAGE" > /dev/null || { echo "🚨 이미지를 받지 못했습니다: $IMAGE"; exit 1; }
done

# pull 은 이미지가 서버에 있어도 저장소에 접속한다 → 받기에 실패해도 서버에 이미 있으면 그것으로 계속한다
if ! docker pull --quiet "$PG_IMAGE" > /dev/null; then
  if docker image inspect "$PG_IMAGE" > /dev/null 2>&1; then
    echo "⚠️ $PG_IMAGE 받기 실패. 서버에 있는 이미지로 계속합니다"
  else
    echo "🚨 $PG_IMAGE 를 받지 못했고 서버에도 없습니다"; exit 1
  fi
fi
