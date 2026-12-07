#!/bin/bash
# 🏷️ 실행기 이미지 태그 = 실행기 이미지에 들어가는 파일들의 지문 (#467)
#   bash infra/executor/image-tag.sh   → exec-<12자리>
#   ai.yml(빌드) · deploy-prod.sh(prod 배포) 가 같은 규칙을 쓴다
#   AI 서비스 이미지(tree-<ai 폴더 지문>)와 따로 둔다: 프롬프트만 바뀐 AI 배포가 실행기를 다시 띄우지 않게
#   지문 대상 = Dockerfile.executor 의 COPY 원본 전부 + Dockerfile 자신 (COPY 목록이 바뀌면 지문도 바뀐다)
set -euo pipefail
cd "$(dirname "$0")/../.."
SOURCES=$(awk '$1 == "COPY" { for (i = 2; i < NF; i++) print "ai/" $i }' ai/Dockerfile.executor)
[ -n "$SOURCES" ] || { echo "🚨 ai/Dockerfile.executor 에서 COPY 원본을 찾지 못했습니다" >&2; exit 1; }
# rev-parse 를 한 번에 부른다 → 경로 하나라도 없으면 여기서 멈춘다 (while 안에서는 실패가 묻혔다). 지문 값은 전과 같다
HASHES=$({ echo ai/Dockerfile.executor; echo "$SOURCES"; } | sort -u | sed 's/^/HEAD:/' | xargs git rev-parse)
echo "$HASHES" | sha1sum | cut -c1-12 | sed 's/^/exec-/'
