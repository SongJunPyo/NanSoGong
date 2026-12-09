#!/bin/bash
# 🎬 발표용 데모 데이터(매장 · 메뉴 · 매출 등)를 한 번에 넣는다. 이 폴더의 *.sql 을 이름 순서대로 실행
#
#   내 PC (docker compose 의 postgres):
#     bash infra/demo-data/load.sh local
#     (dev 서버는 팀 공용 온프레미스 DB 를 쓰고 postgres 컨테이너가 없어서 이 방법을 쓰지 않는다: README.md)
#   prod (CodeDeploy 가 서버 EC2 의 /opt/nansogong/deploy/demo-data 에 함께 깔아 둔다):
#     SSM Session Manager 로 prod 서버 EC2 한 대에 접속 → sudo bash /opt/nansogong/deploy/demo-data/load.sh aws
#     (DB 주소 · 계정은 서버가 쓰는 /etc/nansogong/app.env 에서 읽는다. RDS 는 private 이라 서버 EC2 에서만 닿는다)
#
#   파일을 넘기면 그 파일만 실행한다 (이 폴더 기준 경로). psql 옵션은 PSQL_ARGS 로 더한다:
#     PSQL_ARGS="-v merchant_id=123456" bash infra/demo-data/load.sh local optional/12_toss_pos_real_link.sql
#
#   내일 시연용으로 미래 판매까지 미리 만들 때 (README.md 의 "미래 판매 미리 만들기"):
#     DEMO_SALES_THROUGH=2026-12-10 DEMO_STOCK_AT='2026-12-10 15:00' bash infra/demo-data/load.sh local
#     (aws 는 sudo 가 환경 변수를 지우므로: sudo DEMO_SALES_THROUGH=… DEMO_STOCK_AT=… bash …/load.sh aws)
#
#   SQL 은 여러 번 실행해도 결과가 같게 쓴다 (README.md 의 규칙). 하나라도 실패하면 그 파일 전체가 취소되고 멈춘다
set -euo pipefail
cd "$(dirname "$0")"
MODE=${1:?"local 또는 aws"}

shopt -s nullglob
FILES=( [0-9]*.sql )
[ $# -gt 1 ] && FILES=( "${@:2}" )
if [ ${#FILES[@]} -eq 0 ]; then
  echo "넣을 SQL 파일이 아직 없습니다 (README.md 참고: 01_store.sql 처럼 숫자로 시작하는 파일)"; exit 0
fi

# 선택: 판매를 이 날짜까지 만든다(YYYY-MM-DD, 미래 포함) · A 재고를 이 시각(KST)에 맞춘다. 없으면 적재 시각까지 · 적재 시각
PSQL_VARS=()
[ -n "${DEMO_SALES_THROUGH:-}" ] && PSQL_VARS+=(-v "demo_sales_through=$DEMO_SALES_THROUGH")
[ -n "${DEMO_STOCK_AT:-}" ] && PSQL_VARS+=(-v "demo_stock_at=$DEMO_STOCK_AT")

case "$MODE" in
  local)
    cd ../..                                         # docker-compose.yml 이 있는 곳
    [ -f .env ] && set -a && . ./.env && set +a
    run_sql() { docker compose exec -T postgres psql -v ON_ERROR_STOP=1 --single-transaction \
                  -U "${DB_USER:-dev}" -d "${DB_NAME:-nansogong}" < "infra/demo-data/$1"; }
    ;;
  aws)
    ENV_FILE=/etc/nansogong/app.env
    [ -r "$ENV_FILE" ] || { echo "🚨 $ENV_FILE 를 읽을 수 없습니다 (서버 EC2 에서 sudo 로 실행)"; exit 1; }
    DB_URL=$(grep '^DB_URL=' "$ENV_FILE" | cut -d= -f2-)
    PGUSER=$(grep '^DB_USER=' "$ENV_FILE" | cut -d= -f2-)
    PGPASSWORD=$(grep '^DB_PASSWORD=' "$ENV_FILE" | cut -d= -f2-)
    HOSTPORT_DB=${DB_URL#jdbc:postgresql://}          # host:5432/nansogong
    PGHOST=${HOSTPORT_DB%%:*} PGDATABASE=${HOSTPORT_DB##*/} PGSSLMODE=require
    export PGUSER PGPASSWORD PGHOST PGDATABASE PGSSLMODE
    run_sql() { docker run --rm -i -e PGHOST -e PGUSER -e PGPASSWORD -e PGDATABASE -e PGSSLMODE \
                  postgres:17-alpine psql -v ON_ERROR_STOP=1 --single-transaction ${PSQL_ARGS:-} < "$1"; }
    ;;
  *) echo "local 또는 aws"; exit 1 ;;
esac

for f in "${FILES[@]}"; do
  echo "▶ $f"
  run_sql "$f"
done
echo "✅ 데모 데이터 ${#FILES[@]}개 파일 적용 완료"
