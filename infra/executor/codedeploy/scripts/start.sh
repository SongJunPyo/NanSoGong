#!/bin/bash
# prod 실행기 CodeDeploy ApplicationStart: 묶음의 image.env(EXECUTOR_TAG)로 run.sh 실행 (#467)
set -euo pipefail
DIR=/opt/nansogong/executor-deploy
. "$DIR/image.env"
bash "$DIR/run.sh" "${EXECUTOR_TAG:?image.env 에 EXECUTOR_TAG 가 없습니다}"
