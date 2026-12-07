#!/bin/bash
# 🏷️ 실행기 이미지 태그 = 실행기 이미지에 들어가는 파일들의 지문 (#467)
#   bash infra/executor/image-tag.sh   → exec-<12자리>
#   ai.yml(빌드) · deploy-prod.sh(prod 배포) 가 같은 규칙을 쓴다
#   AI 서비스 이미지(tree-<ai 폴더 지문>)와 따로 둔다: 프롬프트만 바뀐 AI 배포가 실행기를 다시 띄우지 않게
#   지문 대상 = Dockerfile.executor 의 COPY 원본 전부 + Dockerfile 자신 (COPY 목록이 바뀌면 지문도 바뀐다)
set -euo pipefail
cd "$(dirname "$0")/../.."
SOURCES=$(awk '$1 == "COPY" { for (i = 2; i < NF; i++) print "ai/" $i }' ai/Dockerfile.executor)
{ echo ai/Dockerfile.executor; echo "$SOURCES"; } | sort -u |
  while read -r path; do git rev-parse "HEAD:$path"; done |
  sha1sum | cut -c1-12 | sed 's/^/exec-/'
