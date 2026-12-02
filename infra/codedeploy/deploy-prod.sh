#!/bin/bash
# 🚀 prod 배포 스크립트 — .github/workflows/deploy-prod.yml 이 저장소 맨 위(main 최신 checkout)에서 실행한다
#
#   wait-images : main 최신의 backend · ai 지문 태그를 정하고, 두 이미지가 ECR 에 생길 때까지 기다린다 (빌드 역할)
#                 GITHUB_OUTPUT 에 api_tag · ai_tag 를 남긴다
#   deploy      : (승인 뒤) main 최신이 그 태그와 같으면 묶음 → S3 → CodeDeploy → 완료 대기 (prod 배포 역할)
#                 다르면 건너뛴다: 그사이 backend · ai 가 바뀐 커밋이 들어왔고, 그 커밋의 실행이 배포한다
#
#   서버(nansogong-api) · AI(nansogong-ai) 이미지는 항상 같은 커밋의 짝으로 배포한다 (Spring ↔ Python 내부 API 계약이 맞게)
#   묶음 = appspec · scripts + image.env(서버 · AI 이미지 주소) + demo-data + ai-db(AI 작업 저장소 준비)
set -euo pipefail
MODE=${1:?"사용법: $0 wait-images|deploy"}
: "${AWS_REGION:?}"
cd "$(dirname "$0")/../.."

tag_of() { echo "tree-$(git rev-parse "HEAD:$1" | cut -c1-12)"; }   # backend.yml · ai.yml 의 build 와 같은 규칙
NOW_API=$(tag_of backend)
NOW_AI=$(tag_of ai)

case "$MODE" in
  wait-images)
    exists() { aws ecr describe-images --region "$AWS_REGION" --repository-name "$1" --image-ids imageTag="$2" > /dev/null 2>&1; }
    echo "main $(git rev-parse --short HEAD): api $NOW_API · ai $NOW_AI"
    MISSING=""
    for i in $(seq 1 60); do                                        # 30초 × 60 = 30분
      MISSING=""
      exists nansogong-api "$NOW_API" || MISSING="$MISSING nansogong-api:$NOW_API"
      exists nansogong-ai  "$NOW_AI"  || MISSING="$MISSING nansogong-ai:$NOW_AI"
      if [ -z "$MISSING" ]; then
        echo "두 이미지 모두 ECR 에 있음"
        { echo "api_tag=$NOW_API"; echo "ai_tag=$NOW_AI"; } >> "$GITHUB_OUTPUT"
        exit 0
      fi
      echo "기다리는 중 (없음:$MISSING, $((i * 30))초)"
      sleep 30
    done
    echo "🚨 30분 안에 이미지가 생기지 않았습니다 (없음:$MISSING)"
    echo "   - main 의 backend · ai 워크플로가 실패했는지 확인하세요 (테스트 · 빌드)"
    echo "   - 워크플로가 돌지 않았다면(오래된 이미지가 ECR 정리 규칙으로 지워진 경우) Actions 에서 그 워크플로를 main 으로 Run workflow → 끝나면 deploy-prod 를 다시 실행"
    exit 1
    ;;

  deploy)
    : "${API_TAG:?}" "${AI_TAG:?}" "${CODEDEPLOY_APP:?}" "${CODEDEPLOY_GROUP:?}" "${ARTIFACT_BUCKET:?}"
    if [ "$NOW_API" != "$API_TAG" ] || [ "$NOW_AI" != "$AI_TAG" ]; then
      echo "ℹ️ 승인을 기다리는 동안 main 의 backend · ai 가 바뀌었습니다 (api $API_TAG → $NOW_API · ai $AI_TAG → $NOW_AI)"
      echo "   그 커밋의 deploy-prod 실행이 배포하므로 건너뜁니다"
      exit 0
    fi
    ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
    REGISTRY="$ACCOUNT.dkr.ecr.$AWS_REGION.amazonaws.com"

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
    echo "배포할 이미지: api $API_TAG · ai $AI_TAG (main $(git rev-parse --short HEAD))"

    KEY="prod/${API_TAG}-${AI_TAG}-${GITHUB_RUN_ID:-manual}-${GITHUB_RUN_ATTEMPT:-1}.zip"
    (cd bundle && zip -qr ../bundle.zip .)
    aws s3 cp --quiet bundle.zip "s3://$ARTIFACT_BUCKET/$KEY"

    # 설명에 커밋 · 태그를 남긴다 → 급할 때 CodeDeploy 콘솔에서 예전 성공 배포를 찾아 다시 배포할 수 있다
    ID=$(aws deploy create-deployment \
           --application-name "$CODEDEPLOY_APP" \
           --deployment-group-name "$CODEDEPLOY_GROUP" \
           --s3-location "bucket=$ARTIFACT_BUCKET,key=$KEY,bundleType=zip" \
           --description "$(git rev-parse --short HEAD) api $API_TAG ai $AI_TAG" \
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
    ;;

  *) echo "사용법: $0 wait-images|deploy"; exit 1 ;;
esac
