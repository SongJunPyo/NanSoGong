#!/bin/bash
# 📡 GitHub Actions 에서 dev 실행기 EC2 에 run.sh 를 원격 실행한다 (SSM Run Command, SSH 없이) — #467
#   bash infra/executor/run-remote.sh exec-abc123
#   필요: 환경변수 DEV_EXECUTOR_INSTANCE_ID, AWS 자격 증명(dev 배포 역할), aws CLI
#   실행기 EC2 에는 저장소가 없다 → run.sh 내용을 명령에 실어 보낸다 (base64)
set -euo pipefail
TAG=${1:?이미지 태그}
INSTANCE=${DEV_EXECUTOR_INSTANCE_ID:?DEV_EXECUTOR_INSTANCE_ID 가 없습니다}
REGION=${AWS_REGION:-ap-northeast-2}
SCRIPT=$(base64 -w0 "$(dirname "$0")/run.sh")

CMD="echo $SCRIPT | base64 -d > /tmp/executor-run.sh && bash /tmp/executor-run.sh $TAG"
COMMAND_ID=$(aws ssm send-command --region "$REGION" \
  --instance-ids "$INSTANCE" \
  --document-name AWS-RunShellScript \
  --comment "nansogong dev executor $TAG" \
  --parameters "{\"commands\":[\"$CMD\"],\"executionTimeout\":[\"600\"]}" \
  --query Command.CommandId --output text)
echo "SSM 명령 $COMMAND_ID → $INSTANCE : run.sh $TAG"

for i in $(seq 1 60); do
  sleep 10
  STATUS=$(aws ssm get-command-invocation --region "$REGION" --command-id "$COMMAND_ID" --instance-id "$INSTANCE" \
             --query Status --output text 2>/dev/null || echo Pending)
  case "$STATUS" in
    Pending|InProgress|Delayed) echo "진행 중 ($STATUS, ${i}0초)" ;;
    *) break ;;
  esac
done

aws ssm get-command-invocation --region "$REGION" --command-id "$COMMAND_ID" --instance-id "$INSTANCE" \
  --query '[StandardOutputContent, StandardErrorContent]' --output text
[ "$STATUS" = "Success" ] || { echo "🚨 dev 실행기 갱신 실패: $STATUS"; exit 1; }
