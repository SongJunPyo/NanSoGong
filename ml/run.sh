#!/bin/bash
# 🤖 수요 예측 단계를 ml 컨테이너에서 실행한다 (LightGBM 이 필요한 라이브러리가 이미지에 있다)
#
#   bash ml/run.sh data       # 1단계 데이터 준비
#   bash ml/run.sh features   # 2단계 피처
#   bash ml/run.sh train      # 3 · 4단계 학습 · 구간 예측 → ml/data/models/
#   bash ml/run.sh predict    # 5단계 다음 14일 예측 미리보기 (DB 에 쓰지 않는다)
#   bash ml/run.sh test       # 계산 규칙 단위 테스트 (DB 없이)
#   bash ml/run.sh consumption | stock | policy | simulate   # 재료 소모량 · 재고 · 발주 추천 · 시뮬레이션 (nansogong_ml/replenishment)
#
# DB 접속 정보는 .env 에서 읽는다 (코드에 쓰지 않는다)
#   ML_DATABASE_URL 이 있으면 그 주소 (예: postgresql+psycopg://user:pw@host:5432/db)
#   없으면 DB_URL(jdbc:postgresql://host:port/db) · DB_USER · DB_PASSWORD 로 만든다 → 서버와 같은 DB (지금은 팀 공용 DB)
#   DB_URL 이 localhost 면 docker compose 의 postgres 컨테이너로 바꾼다
set -euo pipefail
cd "$(dirname "$0")/.."
STEP=${1:?"data | features | train | predict | test | consumption | stock | policy | simulate"}; shift

if [ "$STEP" = test ]; then   # 단위 테스트는 DB 가 필요 없다
  exec docker compose --profile ml run --rm --no-deps ml python -m pytest -q tests "$@"
fi

[ -f .env ] && set -a && . ./.env && set +a

if [ -n "${ML_DATABASE_URL:-}" ]; then
  DATABASE_URL=$ML_DATABASE_URL
else
  HOSTPORT_DB=${DB_URL:-jdbc:postgresql://localhost:5432/${DB_NAME:-nansogong}}
  HOSTPORT_DB=${HOSTPORT_DB#jdbc:postgresql://}
  HOSTPORT_DB=${HOSTPORT_DB/localhost:/postgres:}
  HOSTPORT_DB=${HOSTPORT_DB/127.0.0.1:/postgres:}
  # 비밀번호에 @ · : 같은 글자가 있어도 주소가 깨지지 않게 인코딩
  PW=$(DB_PASSWORD="${DB_PASSWORD:-dev}" python3 -c 'import os, urllib.parse; print(urllib.parse.quote(os.environ["DB_PASSWORD"], safe=""))')
  DATABASE_URL="postgresql+psycopg://${DB_USER:-dev}:${PW}@${HOSTPORT_DB}"
fi
export DATABASE_URL   # -e DATABASE_URL (값 없이) → 명령줄에 비밀번호가 보이지 않는다

case "$STEP" in
  consumption|stock|policy|simulate) MODULE="nansogong_ml.replenishment.${STEP}" ;;   # 재료 · 재고 · 발주 추천
  *)                                 MODULE="nansogong_ml.forecast.${STEP}" ;;        # 수요 예측
esac
docker compose --profile ml run --rm -e DATABASE_URL ml python -m "$MODULE" "$@"
