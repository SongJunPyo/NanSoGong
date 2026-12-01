#!/bin/bash
# AfterInstall: 이번에 배포할 이미지(image.env 의 API_IMAGE · AI_IMAGE)를 ECR 에서 받는다
#   + AI 작업 저장소 준비용 postgres 이미지 (start.sh → ai-db/init.sh aws)
#   이미지가 ECR 에 없으면 여기서 실패 → 배포 실패 → 직전 버전으로 자동 롤백
set -euo pipefail
source /opt/nansogong/deploy/image.env        # API_IMAGE=<계정>.dkr.ecr.<리전>.amazonaws.com/nansogong-api:tree-xxxx, AI_IMAGE=.../nansogong-ai:tree-yyyy
source /etc/nansogong/infra.env               # AWS_REGION (EC2 User data 가 작성)

REGISTRY=${API_IMAGE%%/*}
aws ecr get-login-password --region "$AWS_REGION" | docker login --username AWS --password-stdin "$REGISTRY" > /dev/null
for IMAGE in "$API_IMAGE" "$AI_IMAGE" postgres:17-alpine; do
  docker pull --quiet "$IMAGE" > /dev/null || { echo "🚨 이미지를 받지 못했습니다: $IMAGE (ECR 에 없으면 dev 에서 그 워크플로를 먼저 실행)"; exit 1; }
done
