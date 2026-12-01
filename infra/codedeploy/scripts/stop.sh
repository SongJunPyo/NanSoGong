#!/bin/bash
# ApplicationStop: 떠 있는 컨테이너를 끈다 (처음 배포라 없으면 그냥 넘어간다)
#   🚨 이 단계만 "직전 버전" 의 스크립트로 실행된다 → 새 컨테이너를 추가하면 start.sh 도 같은 이름을 먼저 지운다
#   AI 워커는 종료 신호를 받으면 지금 작업을 끝내고 멈춘다. 40초 안에 못 끝내면 강제로 끄고,
#   그 작업은 기한(lease)이 지난 뒤 다른 서버의 워커가 체크포인트에서 이어 간다
set -euo pipefail
docker stop -t 40 nansogong-ai-worker > /dev/null 2>&1 || true
docker rm -f nansogong-ai-worker nansogong-ai-api nansogong-api > /dev/null 2>&1 || true
