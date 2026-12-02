#!/bin/bash
# ValidateService: 서버 · AI 가 진짜로 요청을 받을 수 있을 때까지 기다린다. 5분 안에 안 되면 배포 실패 → 자동 롤백
#   서버: /actuator/health 가 UP
#   AI API: 컨테이너 헬스체크(ai/Dockerfile HEALTHCHECK, /health)가 healthy
#   AI 워커: 계속 떠 있다 (필수 환경변수가 없으면 이름만 알리고 바로 끝나서 재시작을 반복한다)
# 실패 원인은 CloudWatch Logs 의 /nansogong/<env>/api 에서 본다 (스트림 <호스트> · <호스트>-ai-api · <호스트>-ai-worker · <호스트>-ai-setup)
set -uo pipefail

running() { [ "$(docker inspect -f '{{.State.Running}}' "$1" 2>/dev/null)" = true ]; }
fail() {
  echo "🚨 $1"
  for c in nansogong-api nansogong-ai-api nansogong-ai-worker; do
    echo "── $c 마지막 로그"; docker logs --tail 30 "$c" 2>&1 || true
  done
  exit 1
}

for i in $(seq 1 56); do
  API_UP=""; AI_UP=""
  curl -fsS http://localhost:8080/actuator/health 2>/dev/null | grep -q '"UP"' && API_UP=yes
  [ "$(docker inspect -f '{{.State.Health.Status}}' nansogong-ai-api 2>/dev/null)" = healthy ] && AI_UP=yes
  for c in nansogong-api nansogong-ai-api nansogong-ai-worker; do
    running "$c" || [ "$(docker inspect -f '{{.State.Restarting}}' "$c" 2>/dev/null)" = true ] || fail "$c 컨테이너가 꺼졌습니다"
  done
  # 워커가 재시작을 반복하면(필수 환경변수 없음 등) 실패로 본다
  RESTARTS=$(docker inspect -f '{{.RestartCount}}' nansogong-ai-worker 2>/dev/null || echo 0)
  [ "$RESTARTS" -ge 3 ] && fail "AI 워커가 ${RESTARTS}번 다시 시작했습니다"
  if [ -n "$API_UP" ] && [ -n "$AI_UP" ] && running nansogong-ai-worker; then
    echo "서버 · AI 정상 (${i}번째 확인)"; exit 0
  fi
  sleep 5
done
fail "5분 안에 서버 /actuator/health UP · AI API healthy 가 되지 않았습니다"
