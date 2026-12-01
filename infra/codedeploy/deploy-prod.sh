#!/bin/bash
# 🚀 prod 배포: 배포 묶음 만들기 → S3 업로드 → CodeDeploy 배포 → 끝날 때까지 기다리기
#   GitHub Actions 의 backend.yml · ai.yml 의 deploy-prod 잡이 저장소 맨 위에서 실행한다 (prod 배포 역할로)
#
#   서버(nansogong-api) · AI(nansogong-ai) 이미지를 항상 짝으로 배포한다
#     태그 = 이 커밋의 backend · ai 폴더 지문(git tree 해시). 두 워크플로의 build 잡과 같은 규칙이라
#     어느 워크플로가 배포해도 같은 커밋이면 같은 묶음이 된다. 예전 실행을 Re-run 하면 그때의 짝으로 롤백된다
#     ECR 에 이미지가 없으면 서버의 pull.sh 가 실패하고 CodeDeploy 가 자동으로 롤백한다
#
#   묶음 = appspec · scripts + image.env(이번 이미지 주소) + demo-data + ai-db(AI 작업 저장소 준비)
#   필요한 환경변수: AWS_REGION CODEDEPLOY_APP CODEDEPLOY_GROUP ARTIFACT_BUCKET
set -euo pipefail
: "${AWS_REGION:?}" "${CODEDEPLOY_APP:?}" "${CODEDEPLOY_GROUP:?}" "${ARTIFACT_BUCKET:?}"
cd "$(dirname "$0")/../.."

ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
REGISTRY="$ACCOUNT.dkr.ecr.$AWS_REGION.amazonaws.com"
API_TAG="tree-$(git rev-parse HEAD:backend | cut -c1-12)"
AI_TAG="tree-$(git rev-parse HEAD:ai | cut -c1-12)"

rm -rf bundle bundle.zip
mkdir -p bundle/ai-db
cp -r infra/codedeploy/appspec.yml infra/codedeploy/scripts bundle/
cp -r infra/demo-data bundle/demo-data
cp infra/ai-db/init.sh infra/ai-db/init.sql bundle/ai-db/
{
  echo "API_IMAGE=$REGISTRY/nansogong-api:$API_TAG"
  echo "AI_IMAGE=$REGISTRY/nansogong-ai:$AI_TAG"
} > bundle/image.env
chmod +x bundle/scripts/*.sh bundle/demo-data/*.sh bundle/ai-db/*.sh
echo "배포할 이미지: api $API_TAG · ai $AI_TAG"

KEY="prod/${API_TAG}-${AI_TAG}-${GITHUB_RUN_ID:-manual}-${GITHUB_RUN_ATTEMPT:-1}.zip"
(cd bundle && zip -qr ../bundle.zip .)
aws s3 cp --quiet bundle.zip "s3://$ARTIFACT_BUCKET/$KEY"

ID=$(aws deploy create-deployment \
       --application-name "$CODEDEPLOY_APP" \
       --deployment-group-name "$CODEDEPLOY_GROUP" \
       --s3-location "bucket=$ARTIFACT_BUCKET,key=$KEY,bundleType=zip" \
       --description "${GITHUB_SHA:-manual} api $API_TAG ai $AI_TAG" \
       --query deploymentId --output text)
echo "CodeDeploy 배포 $ID (콘솔: CodeDeploy > 배포 에서 진행 상황 확인)"
for i in $(seq 1 60); do
  STATUS=$(aws deploy get-deployment --deployment-id "$ID" --query deploymentInfo.status --output text)
  case "$STATUS" in
    Succeeded) echo "✅ prod 배포 완료"; exit 0 ;;
    Failed|Stopped) aws deploy get-deployment --deployment-id "$ID" --query deploymentInfo.errorInformation; exit 1 ;;
    *) echo "진행 중 ($STATUS, $((i*20))초)"; sleep 20 ;;
  esac
done
echo "🚨 20분 안에 끝나지 않았습니다"; exit 1
