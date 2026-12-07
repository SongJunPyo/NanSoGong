#!/bin/bash
# 🚀 prod 배포 스크립트 — .github/workflows/deploy-prod.yml 이 저장소 맨 위(main 최신 checkout)에서 실행한다
#
#   plan        : 지금 main 의 서버 · 화면 · 실행기 지문을 GitHub 배포 기록(마지막 성공)과 비교해서 무엇을 배포할지 정한다
#                 GITHUB_OUTPUT: server_needed · web_needed · executor_needed · server_fp · web_fp · executor_fp
#   wait-images : 배포할 이미지(서버 · AI 짝, 실행기)가 ECR 에 생길 때까지 기다린다 (빌드 역할)
#                 입력: SERVER_NEEDED · EXECUTOR_NEEDED.  GITHUB_OUTPUT: api_tag · ai_tag · executor_tag (기다린 것만)
#   check-tip   : (승인 뒤) main 최신의 지문이 plan 때와 같은지. 다르면 stale=true → 이 실행은 배포하지 않는다
#                 (그사이 들어온 커밋의 실행이 배포한다)
#   deploy      : 서버 · AI 묶음 → S3 → CodeDeploy → 완료 대기 (prod 배포 역할)
#   deploy-executor : 실행기 묶음 → S3 → CodeDeploy(실행기 배포 그룹) → 완료 대기 (prod 배포 역할, #467)
#   web         : 빌드해 둔 화면(dist)을 S3 에 올리고 CloudFront 캐시를 비운다 (prod 배포 역할)
#   record      : 배포 성공을 GitHub 배포 기록(environment prod, task deploy:servers · deploy:web · deploy:executor)에 남긴다
#
#   지문 (같으면 다시 배포하지 않는다)
#     서버 = backend · ai · infra/codedeploy · infra/ai-db · infra/grafana-db · infra/demo-data 폴더 내용 → 이미지와 서버에서 도는 배포 스크립트
#     화면 = frontend 폴더 + deploy-prod.yml 내용 (빌드 환경변수 VITE_* 가 이 워크플로 안에 있다 → 그것만 바꿔도 다시 배포된다)
#     실행기 = 실행기 이미지 태그(infra/executor/image-tag.sh) + infra/executor 폴더 → 실행기 코드가 안 바뀌면 브라우저를 끄지 않는다
#   서버 · AI 이미지는 항상 같은 커밋의 짝으로 배포한다 (Spring ↔ Python 내부 API 계약이 맞게)
#   묶음 = appspec · scripts + image.env(서버 · AI 이미지 주소) + demo-data + ai-db(AI 작업 저장소 준비) + grafana-db(상황판 읽기 전용 계정)
set -euo pipefail
MODE=${1:?"사용법: $0 plan|wait-images|check-tip|deploy|deploy-executor|web|record"}
cd "$(dirname "$0")/../.."

tag_of()    { echo "tree-$(git rev-parse "HEAD:$1" | cut -c1-12)"; }   # 이미지 태그. backend.yml · ai.yml 의 build 와 같은 규칙
server_fp() { git rev-parse HEAD:backend HEAD:ai HEAD:infra/codedeploy HEAD:infra/ai-db HEAD:infra/grafana-db HEAD:infra/demo-data | sha1sum | cut -c1-12; }
web_fp()    { echo "web-$(git rev-parse HEAD:frontend HEAD:.github/workflows/deploy-prod.yml | sha1sum | cut -c1-12)"; }
exec_tag()  { bash infra/executor/image-tag.sh; }                     # ai.yml 의 build-executor 와 같은 규칙
exec_fp()   { local tag dir; tag=$(exec_tag) || return 1; dir=$(git rev-parse HEAD:infra/executor) || return 1; echo "$tag-${dir:0:8}"; }   # 실패를 echo 안에 묻지 않는다

# GitHub 배포 기록에서 그 작업(task)의 마지막 "성공" 지문. 없거나 못 읽으면 빈 값 (→ 배포한다)
#   최신 상태가 아니라 "성공한 적이 있는지"로 본다: GitHub 는 같은 환경에 새 배포가 성공하면 예전 기록에 inactive 상태를 덧붙인다
#   (이 워크플로의 deploy 잡 자체도 environment: prod 배포로 기록된다)
last_fp() {
  local id fp ok
  gh api "repos/$GITHUB_REPOSITORY/deployments?environment=prod&task=$1&per_page=30" \
     --jq '.[] | [.id, (.payload.fingerprint // "")] | @tsv' 2>/dev/null |
  while IFS=$'\t' read -r id fp; do
    ok=$(gh api "repos/$GITHUB_REPOSITORY/deployments/$id/statuses?per_page=100" --jq 'any(.[]; .state == "success")' 2>/dev/null || true)
    if [ "$ok" = true ] && [ -n "$fp" ]; then echo "$fp"; break; fi
  done || true
}

case "$MODE" in
  plan)
    NOW_SERVER=$(server_fp); NOW_WEB=$(web_fp); NOW_EXEC=$(exec_fp)
    if [ "${FORCE:-false}" = true ]; then
      echo "손으로 실행(force): 서버 · 화면 · 실행기를 기록과 상관없이 다시 배포합니다 (실행기는 같은 이미지 · 설정이면 run.sh 가 그대로 둔다)"
      SERVER_NEEDED=true; WEB_NEEDED=true; EXECUTOR_NEEDED=true
    else
      LAST_SERVER=$(last_fp deploy:servers); LAST_WEB=$(last_fp deploy:web); LAST_EXEC=$(last_fp deploy:executor)
      SERVER_NEEDED=$([ "$NOW_SERVER" != "$LAST_SERVER" ] && echo true || echo false)
      WEB_NEEDED=$([ "$NOW_WEB" != "$LAST_WEB" ] && echo true || echo false)
      EXECUTOR_NEEDED=$([ "$NOW_EXEC" != "$LAST_EXEC" ] && echo true || echo false)
      echo "서버 · AI: main $NOW_SERVER / prod ${LAST_SERVER:-기록 없음} → 배포 $SERVER_NEEDED"
      echo "화면     : main $NOW_WEB / prod ${LAST_WEB:-기록 없음} → 배포 $WEB_NEEDED"
      echo "실행기   : main $NOW_EXEC / prod ${LAST_EXEC:-기록 없음} → 배포 $EXECUTOR_NEEDED"
    fi
    {
      echo "server_needed=$SERVER_NEEDED"; echo "web_needed=$WEB_NEEDED"; echo "executor_needed=$EXECUTOR_NEEDED"
      echo "server_fp=$NOW_SERVER"; echo "web_fp=$NOW_WEB"; echo "executor_fp=$NOW_EXEC"
    } >> "$GITHUB_OUTPUT"
    ;;

  wait-images)
    : "${AWS_REGION:?}"
    WANT=""                                                         # 기다릴 "저장소:태그" 목록
    if [ "${SERVER_NEEDED:-false}" = true ]; then
      NOW_API=$(tag_of backend); NOW_AI=$(tag_of ai)
      WANT="$WANT nansogong-api:$NOW_API nansogong-ai:$NOW_AI"
    fi
    if [ "${EXECUTOR_NEEDED:-false}" = true ]; then
      NOW_EXEC_TAG=$(exec_tag)
      WANT="$WANT nansogong-executor:$NOW_EXEC_TAG"
    fi
    exists() { aws ecr describe-images --region "$AWS_REGION" --repository-name "${1%%:*}" --image-ids imageTag="${1#*:}" > /dev/null 2>&1; }
    echo "main $(git rev-parse --short HEAD):$WANT"
    MISSING=""
    for i in $(seq 1 60); do                                        # 30초 × 60 = 30분
      MISSING=""
      for image in $WANT; do exists "$image" || MISSING="$MISSING $image"; done
      if [ -z "$MISSING" ]; then
        echo "이미지 모두 ECR 에 있음"
        {
          [ -z "${NOW_API:-}" ] || { echo "api_tag=$NOW_API"; echo "ai_tag=$NOW_AI"; }
          [ -z "${NOW_EXEC_TAG:-}" ] || echo "executor_tag=$NOW_EXEC_TAG"
        } >> "$GITHUB_OUTPUT"
        exit 0
      fi
      echo "기다리는 중 (없음:$MISSING, $((i * 30))초)"
      sleep 30
    done
    echo "🚨 30분 안에 이미지가 생기지 않았습니다 (없음:$MISSING)"
    echo "   - main 의 backend · ai 워크플로가 실패했는지 확인하세요 (테스트 · 빌드. 실행기 이미지는 ai 워크플로의 build-executor)"
    echo "   - 워크플로가 돌지 않았다면(오래된 이미지가 ECR 정리 규칙으로 지워진 경우) Actions 에서 그 워크플로를 main 으로 Run workflow → 끝나면 deploy-prod 를 다시 실행"
    exit 1
    ;;

  check-tip)
    : "${SERVER_FP:?}" "${WEB_FP:?}" "${EXECUTOR_FP:?}"
    NOW_SERVER=$(server_fp); NOW_WEB=$(web_fp); NOW_EXEC=$(exec_fp)
    if [ "$NOW_SERVER" != "$SERVER_FP" ] || [ "$NOW_WEB" != "$WEB_FP" ] || [ "$NOW_EXEC" != "$EXECUTOR_FP" ]; then
      echo "ℹ️ 승인을 기다리는 동안 main 이 바뀌었습니다 (서버 $SERVER_FP → $NOW_SERVER · 화면 $WEB_FP → $NOW_WEB · 실행기 $EXECUTOR_FP → $NOW_EXEC)"
      echo "   그 커밋의 deploy-prod 실행이 배포하므로 이 실행은 배포하지 않습니다"
      echo "stale=true" >> "$GITHUB_OUTPUT"
    else
      echo "stale=false" >> "$GITHUB_OUTPUT"
    fi
    ;;

  deploy)
    : "${AWS_REGION:?}" "${API_TAG:?}" "${AI_TAG:?}" "${CODEDEPLOY_APP:?}" "${CODEDEPLOY_GROUP:?}" "${ARTIFACT_BUCKET:?}"
    ACCOUNT=$(aws sts get-caller-identity --query Account --output text)
    REGISTRY="$ACCOUNT.dkr.ecr.$AWS_REGION.amazonaws.com"

    rm -rf bundle bundle.zip
    mkdir -p bundle/ai-db bundle/grafana-db
    cp -r infra/codedeploy/appspec.yml infra/codedeploy/scripts bundle/
    cp -r infra/demo-data bundle/demo-data
    cp infra/ai-db/init.sh infra/ai-db/init.sql bundle/ai-db/
    cp infra/grafana-db/init.sh infra/grafana-db/init.sql bundle/grafana-db/
    {
      echo "API_IMAGE=$REGISTRY/nansogong-api:$API_TAG"
      echo "AI_IMAGE=$REGISTRY/nansogong-ai:$AI_TAG"
    } > bundle/image.env
    chmod +x bundle/scripts/*.sh bundle/demo-data/*.sh bundle/ai-db/*.sh bundle/grafana-db/*.sh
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
        Succeeded) echo "✅ prod 서버 · AI 배포 완료"; exit 0 ;;
        Failed|Stopped) aws deploy get-deployment --deployment-id "$ID" --query deploymentInfo.errorInformation; exit 1 ;;
        *) echo "진행 중 ($STATUS, $((i*20))초)"; sleep 20 ;;
      esac
    done
    echo "🚨 20분 안에 끝나지 않았습니다"; exit 1
    ;;

  deploy-executor)
    # 실행기 EC2 1대에 infra/executor/run.sh 를 CodeDeploy 로 실행한다 (실행기 전용 배포 그룹, 앱 배포와 따로)
    #   실행기 설정(SPRING_BASE_URL = https://<ApiDomainName> 등)은 실행기 EC2 의 /etc/nansogong/infra.env (prod.yml). 없으면 run.sh 가 실패 → 자동 롤백
    : "${AWS_REGION:?}" "${EXECUTOR_TAG:?}" "${CODEDEPLOY_APP:?}" "${CODEDEPLOY_EXECUTOR_GROUP:?}" "${ARTIFACT_BUCKET:?}"
    rm -rf executor-bundle executor-bundle.zip
    mkdir -p executor-bundle
    cp -r infra/executor/codedeploy/appspec.yml infra/executor/codedeploy/scripts infra/executor/run.sh executor-bundle/
    echo "EXECUTOR_TAG=$EXECUTOR_TAG" > executor-bundle/image.env
    chmod +x executor-bundle/scripts/*.sh executor-bundle/run.sh
    echo "배포할 실행기 이미지: $EXECUTOR_TAG (main $(git rev-parse --short HEAD))"

    KEY="prod-executor/${EXECUTOR_TAG}-${GITHUB_RUN_ID:-manual}-${GITHUB_RUN_ATTEMPT:-1}.zip"
    (cd executor-bundle && zip -qr ../executor-bundle.zip .)
    aws s3 cp --quiet executor-bundle.zip "s3://$ARTIFACT_BUCKET/$KEY"

    ID=$(aws deploy create-deployment \
           --application-name "$CODEDEPLOY_APP" \
           --deployment-group-name "$CODEDEPLOY_EXECUTOR_GROUP" \
           --s3-location "bucket=$ARTIFACT_BUCKET,key=$KEY,bundleType=zip" \
           --description "$(git rev-parse --short HEAD) executor $EXECUTOR_TAG" \
           --query deploymentId --output text)
    echo "CodeDeploy 실행기 배포 $ID"
    for i in $(seq 1 45); do
      STATUS=$(aws deploy get-deployment --deployment-id "$ID" --query deploymentInfo.status --output text)
      case "$STATUS" in
        Succeeded) echo "✅ prod 실행기 배포 완료"; exit 0 ;;
        Failed|Stopped) aws deploy get-deployment --deployment-id "$ID" --query deploymentInfo.errorInformation; exit 1 ;;
        *) echo "진행 중 ($STATUS, $((i*20))초)"; sleep 20 ;;
      esac
    done
    echo "🚨 15분 안에 끝나지 않았습니다"; exit 1
    ;;

  web)
    : "${WEB_BUCKET:?}" "${CF_DISTRIBUTION_ID:?}" "${DIST:?}"
    [ -f "$DIST/index.html" ] || { echo "🚨 $DIST/index.html 이 없습니다 (화면 빌드 결과물)"; exit 1; }
    # dist "안의 파일들" 을 버킷 맨 위에 올리고, 버킷에만 남은 옛 파일은 지운다
    aws s3 sync "$DIST" "s3://$WEB_BUCKET" --delete
    # CloudFront 가 복사해 둔 옛 화면(index.html)을 버린다
    aws cloudfront create-invalidation --distribution-id "$CF_DISTRIBUTION_ID" --paths '/*' --query Invalidation.Id --output text
    echo "✅ prod 화면 배포 완료 ($(web_fp))"
    ;;

  record)
    : "${TASK:?}" "${FINGERPRINT:?}"
    # 기록에 실패해도 배포는 이미 끝났으므로 실패로 만들지 않는다 (다음 배포가 같은 것을 한 번 더 배포할 뿐)
    #   ref 는 브랜치 이름 main (prod 환경의 "Deployment branches: main 만" 규칙에 맞게). 실제로 배포한 커밋은 payload.sha
    SHA=$(git rev-parse HEAD)
    if DEPLOY_ID=$(jq -n --arg sha "$SHA" --arg task "$TASK" --arg fp "$FINGERPRINT" \
          '{ref: "main", environment: "prod", task: $task, payload: {fingerprint: $fp, sha: $sha},
            auto_merge: false, required_contexts: [], description: ("deploy-prod " + $task + " " + $fp)}' |
        gh api "repos/$GITHUB_REPOSITORY/deployments" --input - --jq .id) &&
       gh api "repos/$GITHUB_REPOSITORY/deployments/$DEPLOY_ID/statuses" -f state=success -F auto_inactive=false > /dev/null; then
      echo "GitHub 배포 기록: $TASK $FINGERPRINT ($(git rev-parse --short HEAD))"
    else
      echo "⚠️ GitHub 배포 기록을 남기지 못했습니다 ($TASK). 다음 배포 때 다시 배포됩니다"
    fi
    ;;

  *) echo "사용법: $0 plan|wait-images|check-tip|deploy|deploy-executor|web|record"; exit 1 ;;
esac
