# infra — AWS 서울 리전(ap-northeast-2) · dev / prod 분리

| | dev (작게) | prod |
|---|---|---|
| 구성 | EC2 t4g.medium **1대**에서 docker compose (화면 nginx · 서버 · Redis · 목업 · AI API · AI 워커 · Prometheus · Grafana) + DB 는 팀 공용 온프레미스 PostgreSQL 17 + 브라우저 실행기 EC2 t4g.medium 1대 | CloudFront · S3 · ALB · WAF · ASG(Graviton 2대, 서버마다 Spring · AI API · AI 워커 컨테이너) · RDS Multi-AZ · ElastiCache 2노드 · NAT 2개 · KMS 키 · 브라우저 실행기 EC2 t4g.medium 1대 (ASG 밖) |
| 템플릿 (스택) | `cloudformation/dev.yml` (`nansogong-dev`) | `cloudformation/prod.yml` (`nansogong-prod`, 스택 하나) |
| 배포 시점 | `dev` 머지 | `main` 머지 + 승인 |
| 배포 방식 | Actions → SSM Run Command → `dev/update.sh` (ECR 이미지로 compose 갱신) | Actions(`deploy-prod.yml`) → CodeDeploy (`codedeploy/appspec.yml`, 한 대씩 교체 · 실패 시 자동 롤백) |
| Spring 프로필 | `dev` (Redis 는 같은 EC2 의 컨테이너, DB 는 온프레미스) | `aws,prod` |
| 비밀값 (Secrets Manager) | `nansogong/dev` | `nansogong/prod` + `nansogong/prod/db`(prod 스택이 자동 생성) |
| 접속 | `http://<고정 IP>` (팀원 IP 만 허용) | `https://<도메인>` |
| 하루 비용(대략) | $2.2 (실행기 $1.0 포함, OpenSearch 를 켜면 +$1.4) | $9.8 (실행기 $1.0 포함, 모니터링 서버 +$0.6, OpenSearch +$1.4) |

두 환경은 리소스 · 비밀값 · 배포 권한을 하나도 같이 쓰지 않습니다. 이미지 저장소(ECR)만 공용이고, dev 에서 검증한 이미지를 그대로 prod 에 씁니다.
dev 가 작아서 **네트워크 · 보안 그룹 · IAM · ElastiCache TLS · HTTPS 인증서 · DNS 같은 문제는 dev 에서 드러나지 않습니다.** prod 를 발표 전에 미리 띄워 리허설로 확인합니다.

**모든 작업은 AWS 웹 콘솔에서 합니다.** 내 PC 에 AWS CLI 를 설치하지 않아도 됩니다. 랜덤 값이 필요할 때만 콘솔 안의 CloudShell(`>_` 아이콘)을 씁니다. 예외는 prod 서버 · Grafana 포트 포워딩입니다 ([prod 서버 접속](#prod-서버-접속-내-pc-의-aws-cli--ssm)).

## 파일

| 파일 | 용도 |
|---|---|
| `cloudformation/shared.yml` | (계정에 한 번) ECR 저장소 `nansogong-api` · `nansogong-web` · `nansogong-ai` · `nansogong-executor`, AWS Budgets $100 알림, GitHub OIDC 공급자, 빌드 역할 `nansogong-build` |
| `cloudformation/prod.yml` | prod 전체를 스택 하나로. ① 네트워크: VPC, public · private · data 서브넷 (각 2개 가용 영역), NAT 2개, 보안 그룹 (CloudFront → ALB → 서버 → RDS · Redis) ② 데이터: RDS PostgreSQL 17 Multi-AZ (timezone=Asia/Seoul), ElastiCache Redis 7.1 2노드(TLS), DB 비밀번호 자동 생성 ③ 앱: ALB(HTTPS) · WAF · ASG(t4g, arm64) · CodeDeploy · S3(화면 · 배포 묶음) · CloudFront · Route 53 · CloudWatch 알람, 배포 역할 `nansogong-deploy-prod` ④ 브라우저 실행기 EC2 1대 (보안 그룹 · 역할 · 자동 복구 알람 · 전용 CodeDeploy 배포 그룹) |
| `cloudformation/dev.yml` | dev EC2 1대 (Docker · compose 설치, 고정 IP, SSM 접속, ECR · `nansogong/dev` 읽기 권한), 배포 역할 `nansogong-deploy-dev`, 브라우저 실행기 EC2 1대 |
| `secrets/` | 서버 비밀값(API 키 · JWT 등)을 콘솔에서 넣는 방법과 붙여넣을 JSON 틀 (`secrets/README.md`) |
| `codedeploy/` | prod 배포 설명서(`appspec.yml`)와 단계별 스크립트 (끄기 → 이미지 받기 → 비밀값으로 실행 → 헬스체크). `deploy-prod.sh` 는 Actions(`deploy-prod.yml`)가 main 최신의 서버 · AI 이미지를 기다렸다가 짝으로 묶어 배포하는 스크립트 |
| `dev/update.sh` | dev EC2 에서 최신 설정 · 이미지로 compose 다시 띄우기 |
| `dev/run-remote.sh` | Actions 가 dev EC2 의 `update.sh` 를 SSM 으로 원격 실행 |
| `executor/` | 브라우저 실행기 배포: `run.sh`(실행기 EC2 에서 컨테이너 다시 띄우기) · `image-tag.sh`(이미지 태그) · `run-remote.sh`(dev, SSM) · `codedeploy/`(prod 실행기 배포 묶음) |
| `demo-data/` | 발표용 데모 데이터 SQL 과 넣기 스크립트 (`demo-data/README.md`) |
| `ai-db/init.sh` | AI 작업 저장소(Postgres `ai` 스키마)와 Python 전용 계정 만들기. 내 PC `local`, prod `aws`(배포 때 `start.sh` 가 실행). dev 는 compose 의 `ai-db-init` (`docs/rules/db.md` AI 작업 저장소) |

### GitHub Actions 역할 (스택이 만든다)

| 역할 | 만드는 스택 | 쓸 수 있는 곳 | 권한 | GitHub 에 넣을 곳 (스택 출력) |
|---|---|---|---|---|
| `nansogong-build` | shared | `dev` · `main` 브랜치 | ECR 네 저장소에 이미지 올리기 · `deploy-prod` 의 이미지 확인 | 저장소 Variables `AWS_BUILD_ROLE_ARN` (`BuildRoleArn`) |
| `nansogong-deploy-dev` | dev | Environment `dev` | dev EC2 · dev 실행기 EC2 에 SSM 명령 보내기 | Environment `dev` → `AWS_DEPLOY_ROLE_ARN` (`DeployRoleArn`) |
| `nansogong-deploy-prod` | prod | Environment `prod` | CodeDeploy 배포 · 화면 S3 업로드 · CloudFront 캐시 비우기 | Environment `prod` → `AWS_DEPLOY_ROLE_ARN` (`DeployRoleArn`) |

역할 이름이 정해져 있어서, 스택 검토 화면에서 **"사용자 지정 이름으로 IAM 리소스를 생성할 수 있음을 승인합니다"** 를 체크해야 만들어집니다 (shared · dev · prod).

## 콘솔에서 스택 만들기 (공통)

1. 콘솔 오른쪽 위 리전이 **서울(ap-northeast-2)** 인지 확인
2. CloudFormation > **스택 생성** > **새 리소스 사용(표준)** > **기존 템플릿 선택** > **템플릿 파일 업로드** → `infra/cloudformation/<파일>.yml`
3. 스택 이름 · 파라미터 입력 → 스택 옵션은 기본값 → 검토 화면에서 IAM 승인 체크(나오면) → **제출**
4. **이벤트** 탭에서 `CREATE_COMPLETE` 까지 대기 → **출력** 탭에서 값 복사
   - 실패(`ROLLBACK_COMPLETE`)하면 이벤트 탭의 `CREATE_FAILED` 사유를 보고, 스택을 삭제한 뒤 다시 만든다
   - 템플릿을 업로드하면 S3 에 `cf-templates-...` 버킷이 자동으로 생긴다 (정리할 때 함께 삭제)

## 미리 준비 (계정에 한 번, 비용 거의 없음)

1. 루트 계정 MFA 켜기, 작업용 IAM 사용자 만들기 (콘솔 접근 허용, `AdministratorAccess`). 이후 작업은 이 사용자로
2. 도메인: Route 53 에서 사거나 가진 도메인의 호스팅 영역을 만든다
3. ACM 인증서 2개 (무료, DNS 검증 — 시간이 걸릴 수 있으니 미리). 인증서 상세의 **"Route 53에서 레코드 생성"** 으로 검증
   - CloudFront 용 `<도메인>`: 🚨 **버지니아(us-east-1)** 에서 발급. 서울에서 발급하면 CloudFront 에 붙지 않는다
   - ALB 용 `api.<도메인>`: 서울(ap-northeast-2) 에서 발급
4. 공용 스택 `nansogong-shared` (`shared.yml`)
   - `BudgetEmail`: 예산 알림 메일 / `GitHubRepository`: `SongJunPyo/NanSoGong`
   - `CreateGitHubOidcProvider`: IAM > 자격 증명 공급자에 `token.actions.githubusercontent.com` 이 **이미 있으면 `false`**, 없으면 `true`
   - IAM 승인 체크 → 만든 뒤 출력 `BuildRoleArn` 을 GitHub 저장소 Settings > Secrets and variables > Actions > Variables 의 `AWS_BUILD_ROLE_ARN` 에
   - 이미 만든 스택에 새 ECR 저장소(`nansogong-ai` · `nansogong-executor`)를 추가할 때: 스택 선택 > **업데이트** > **현재 템플릿 교체** > `shared.yml` 업로드 > 입력값은 그대로 > IAM 승인 체크 → 제출
5. GitHub 저장소 Settings > Environments: `dev`, `prod` 생성. `prod` 에는 **Required reviewers** 와 **Deployment branches: `main` 만**

## dev 만들기 (약 1시간)

1. 비밀값 `nansogong/dev`: [`secrets/README.md`](secrets/README.md) 대로 콘솔에서 (`secrets/dev.example.json` 붙여넣기). 온프레미스 DB 의 `DB_URL` · `DB_USER` · `DB_PASSWORD` 포함
2. 스택 `nansogong-dev` (`dev.yml`)
   - `VpcId`: 기본 VPC / `SubnetId`: 기본 VPC 의 서브넷 아무거나 / `AllowedCidr`: `<내 IP>/32` (https://checkip.amazonaws.com)
   - IAM 승인 체크
   - 팀원 IP 는 EC2 > 보안 그룹 `nansogong-dev` > 인바운드 규칙 편집에서 HTTP 80 으로 한 줄씩 추가
   - 실행기 EC2 `nansogong-dev-executor` 도 함께 생긴다 ([브라우저 실행기](#브라우저-실행기-playwright--chromium))
3. 스택 출력을 GitHub Environment `dev` 의 Variables 에: `DeployRoleArn` → `AWS_DEPLOY_ROLE_ARN`, `InstanceId` → `DEV_INSTANCE_ID`, `ExecutorInstanceId` → `DEV_EXECUTOR_INSTANCE_ID`
   비밀 `nansogong/dev` 에 `EXECUTOR_BASE_URL` = `http://<출력 ExecutorPrivateIp>:10000` (AI 워커 → 실행기)
   온프레미스 DB 방화벽에 스택 출력 `Url` 의 고정 IP 를 `/32` 로 허용한다 (그 IP 하나만)
4. EC2 > 인스턴스 > `nansogong-dev` > 연결 > **Session Manager** 로 접속해서
   ```bash
   sudo -iu ec2-user
   docker run --rm postgres:17-alpine pg_isready -h <DB 주소> -p <포트>   # "accepting connections" 면 DB 에 닿는다
   git clone -b dev https://github.com/SongJunPyo/NanSoGong.git /opt/nansogong
   ```
   (저장소가 private 이면 읽기 전용 fine-grained 토큰으로 clone: `https://<토큰>@github.com/...`)
5. GitHub Actions 에서 `backend` · `frontend` 워크플로를 `dev` 으로 **Run workflow** → ECR 에 이미지가 생기고 dev 가 뜬다
   이미지가 이미 있으면 EC2 에서 바로 `bash /opt/nansogong/infra/dev/update.sh`
   AI 서비스(FastAPI)는 `ai` 워크플로를 같은 방법으로 실행하면 함께 뜬다. 이미지가 없으면 건너뛰므로 서버 · 화면 배포에는 영향이 없다
   (확인: EC2 에서 `cd /opt/nansogong && docker compose -f docker-compose.yml -f docker-compose.dev.yml exec app wget -qO- http://ai-api:8000/health`)
   AI 워커는 비밀 `nansogong/dev` 에 `AI_SERVICE_TOKEN` · `INTERNAL_API_TOKEN` · `AI_DB_PASSWORD` 를 넣으면 다음 `update.sh` 부터 함께 뜬다. 온프레미스 DB 에 `ai` 스키마 · `ai_app` 계정을 자동으로 만든다 (`DB_USER` 에 `CREATEROLE` 권한 필요)
   워커가 실패해도 서버 · 화면은 그대로 돈다. 확인: `docker compose -f docker-compose.yml -f docker-compose.dev.yml ps ai-worker`, 실패 이유: 같은 명령의 `logs ai-db-init ai-migrate ai-worker`
6. 스택 출력 `Url`(`http://<고정 IP>`) 에서 화면, `http://<고정 IP>/api/ping` 에서 연결 확인. 이후 `dev` 머지마다 자동 갱신
7. 데모 데이터: dev 는 팀 공용 온프레미스 DB 라 `load.sh` 를 쓰지 않는다 ([`demo-data/README.md`](demo-data/README.md))

## prod 만들기 (약 1~2시간)

1. 비밀값 `nansogong/prod`: [`secrets/README.md`](secrets/README.md) 대로 (`secrets/prod.example.json`). DB · Redis 값은 넣지 않는다
   - AI 키 `AI_SERVICE_TOKEN` · `INTERNAL_API_TOKEN` · `AI_DB_PASSWORD` 가 없으면 서버가 뜨지 않아 배포가 실패한다. RDS 의 `ai` 스키마 · `ai_app` 계정은 배포 때 자동으로 만든다
2. 스택 `nansogong-prod` (`prod.yml`, 40~50분: RDS Multi-AZ 20~30분 + CloudFront 10~20분)
   - 입력: `Environment=prod`, `DomainName=<도메인>`, `ApiDomainName=api.<도메인>`, `HostedZoneId`(드롭다운), `AlbCertificateArn=<서울 인증서>`, `CloudFrontCertificateArn=<버지니아 인증서>`, 알람 받을 곳 `SlackWorkspaceId` · `SlackChannelId` ([CloudWatch 알람 → 슬랙](#cloudwatch-알람--슬랙-prod)). 나머지는 기본값
   - 예전 데이터로 시작하려면 `DbSnapshotIdentifier` 에 RDS 스냅숏 이름을 넣는다. 비우면 빈 DB ([스냅숏에서 복원](#스냅숏에서-복원-prod))
   - `PosFrameAncestors`: 화면을 iframe 으로 띄워도 되는 토스 POS 탭 출처 (CSP `frame-ancestors`, 공백 구분). 비우면 우리 사이트 안에서만 띄울 수 있어 POS 탭이 열리지 않는다. 값은 테스트 단말기에서 확인한다 ([pos-tab 로그인 유지](../docs/rules/backend.md#로그인-유지--서버-로그아웃))
   - 만들기 전 확인: VPC > 관리형 접두사 목록에서 `com.amazonaws.global.cloudfront.origin-facing` 의 ID 가 `CloudFrontPrefixListId` 기본값(`pl-22a6434b`)과 같은지
   - 스택 옵션 > **스택 실패 옵션: "성공적으로 프로비저닝된 리소스 보존"** 을 권장. 중간(예: CloudFront)에서 실패해도 다 만든 RDS 등을 지우지 않아서, 원인을 고친 뒤 스택 **업데이트**로 이어 갈 수 있다 (기본값이면 전부 지우고 처음부터 다시)
   - IAM 승인 체크
   - 실패하면 이벤트 탭의 `CREATE_FAILED` 사유 확인. PostgreSQL 버전 오류면 RDS > 데이터베이스 생성 화면의 엔진 버전 목록에서 17.x 를 확인해 `DbEngineVersion` 에
   - 실행기 EC2 `nansogong-prod-executor` 도 함께 생긴다 ([브라우저 실행기](#브라우저-실행기-playwright--chromium))

3. prod 스택 출력값을 GitHub Environment `prod` 의 Variables 에

   | 변수 | 출력 |
   |---|---|
   | `AWS_DEPLOY_ROLE_ARN` | `DeployRoleArn` |
   | `CODEDEPLOY_APP` | `CodeDeployApplication` |
   | `CODEDEPLOY_GROUP` | `CodeDeployDeploymentGroup` |
   | `ARTIFACT_BUCKET` | `ArtifactBucket` |
   | `WEB_BUCKET` | `WebBucket` |
   | `CF_DISTRIBUTION_ID` | `DistributionId` |

   `ExecutorDeploymentGroup` 은 Environment 가 아니라 **저장소 Variables** 의 `CODEDEPLOY_EXECUTOR_GROUP` 에 넣는다 (환경이 없는 prepare 잡도 읽는다. 없으면 실행기 배포만 건너뛴다)

4. Actions 의 `deploy-prod` 를 **Run workflow (force 켜짐)** → 승인 → CodeDeploy 첫 배포 → 화면 S3 업로드
   - 🚨 스택을 지웠다가 다시 만든 경우에도 반드시 force 로 실행한다. GitHub 배포 기록은 예전 스택에 배포한 것이 남아 있어서, 그냥 main 머지만 하면 "바뀐 것 없음"으로 보고 새 스택에 아무것도 깔지 않는다 (서버는 비어 있고 화면 버킷도 비어 있다)
5. 데모 데이터: EC2 > prod 서버 한 대 > 연결 > Session Manager → `sudo bash /opt/nansogong/deploy/demo-data/load.sh aws`
   - 스냅숏에서 복원했으면 넣지 않는다 (스냅숏의 데이터를 그대로 쓴다)
6. 확인
   - `https://<도메인>` 접속 · 로그인
   - `https://<도메인>/api/...` 응답 (`/actuator/*` 는 밖에서 403 이 정상)
   - CodeDeploy 콘솔에서 배포 성공, CloudWatch Logs `/nansogong/prod/api` 에 서버 로그
   - CloudWatch 알람이 슬랙 채널로 오는지 확인 ([CloudWatch 알람 → 슬랙](#cloudwatch-알람--슬랙-prod)의 테스트 명령)
7. 장애 리허설
   - EC2 한 대 강제 종료 → ASG 가 새 서버를 띄우고 CodeDeploy 가 자동으로 마지막 버전을 깐다
   - RDS > 재부팅 > "장애 조치로 재부팅" → Standby 로 전환되는 동안(1~2분) 서버가 다시 연결되는지

## 모니터링 (Prometheus · Grafana)

| | dev | prod |
|---|---|---|
| 위치 | dev EC2 의 compose | 모니터링 EC2 1대 (private 서브넷, 인바운드 없음) |
| 만들기 | 비밀 `nansogong/dev` 에 `GRAFANA_ADMIN_PASSWORD` → 스택 · `update.sh` | 비밀 `nansogong/prod/monitoring` 을 먼저 만들고, prod 스택의 `EnableMonitoring` 을 `true` |
| 접속 | 스택 출력 `GrafanaUrl` (`admin`) | 스택 출력 `GrafanaPortForward` 명령 실행 → http://localhost:3000 (`admin`) |
| 설정 반영 | `update.sh` | Session Manager → `sudo bash /opt/nansogong/infra/monitoring/up.sh` |

- 상황판은 둘이다: **난소공 서버 현황**(서버가 살아 있나)과 **난소공 운영 현황**(매장들이 서비스를 제대로 쓰고 있나, [아래](#운영-현황-상황판))
- 문제가 생기면 슬랙 비공개 채널로 알린다 ([슬랙 알림](#슬랙-알림))
- **난소공 서버 현황**은 "한눈에 보기" 만 펼쳐져 있고, 나머지 줄은 제목을 눌러 연다

  | 줄 | 내용 | 데이터 |
  |---|---|---|
  | 한눈에 보기 | 서버 상태 · 요청 · 5xx 비율 · 응답 시간 · 가장 바쁜 서버의 CPU · 메모리 · 디스크 | Prometheus |
  | 배포 · 앱 상태 | 수집 대상 상태, 가동 시간, 재시작 · 배포 횟수, 느린 API · 5xx API | Prometheus |
  | AWS — 앱 트래픽 · DB · 캐시 | ALB · RDS · ElastiCache (prod 만, 1~5분 늦게 보인다) | CloudWatch |
  | 앱 리소스 | Spring(JVM 힙 · GC · DB 연결 풀 · 스레드 · 로그 수준 · CPU) | Prometheus |
  | 서버 (EC2) | 서버별 CPU · 메모리 · 디스크 · 네트워크 · 부하 · 스왑 | node_exporter |
  | 알림 · 오토스케일 · 로그 수집 | CloudWatch 알람 기준선, ASG 대수 · CPU 60% 기준, 로그 유입 · 전달 Lambda · OpenSearch | CloudWatch · Prometheus |

  - 그래프의 보라색 세로선은 앱 재시작 · 배포 시점이다
  - CloudWatch 칸은 EC2 역할로 읽는다 (dev `DevRole`, prod `MonitoringRole`). 🚨 dev 는 **스택 업데이트 후** `update.sh` 를 해야 이 칸이 보인다
- 서버 자원(CPU · 메모리 · 디스크 · 네트워크)은 node_exporter 로 모은다
  - dev: compose 의 `node-exporter` (호스트 네트워크, 9100 은 보안 그룹이 막음)
  - prod: 앱 서버는 시작 템플릿이 설치, 모니터링 서버는 자기 compose 에 포함. 9100 은 모니터링 서버만 읽는다
  - 🚨 prod 시작 템플릿을 바꿔도 **이미 떠 있는 앱 서버에는 적용되지 않는다**. EC2 > Auto Scaling 그룹 > **인스턴스 새로 고침** 으로 교체한다
- 🚨 dev Grafana 는 HTTP 다. 허용 IP 를 좁게 두고, 다른 곳에서 쓰는 비밀번호를 쓰지 않는다
- prod Grafana 를 보는 PC 에는 [prod 서버 접속](#prod-서버-접속-내-pc-의-aws-cli--ssm) 의 "처음 한 번" 설정이 필요하다 (AWS CLI · Session Manager 플러그인 · OTP 역할 프로필). CloudShell 로는 내 브라우저에 연결할 수 없다
- prod 모니터링 서버는 `main` 브랜치를 clone 한다. 이 파일들이 `main` 에 머지된 뒤에 만든다

### 운영 현황 상황판

업무 DB 를 **읽기 전용 계정 `grafana_ro`** 로 읽어 매장 단위 문제를 한 화면에 모은다. 위쪽 `매장` 변수로 매장을 고른다.

| 줄 | 내용 |
|---|---|
| 한눈에 보기 | 매장 수, 판매 끊긴 매장(POS 연결인데 24시간 주문 0건), 연동 문제, 처리 필요 실행(발주 · 쿠폰), 멈춘 AI 작업, 24시간 AI 작업 수 · 실패율, 늦은 정기 작업 |
| 🚨 지금 확인할 것 | 발주 · 쿠폰 실행 문제, AI 작업 실패 · 멈춤(LangSmith 링크), 연동 문제. 비어 있으면 "문제 없음" |
| 매장별 현황 | 온보딩 단계, 마지막 판매 수신, 24시간 주문, 연동, AI 작업 · 실패, 사장님 대기 제안, 처리 필요 실행 |
| AI 작업 | 시간별 성공 · 실패, 작업 종류별 실패율 · 소요 시간, 실패 원인 상위 |
| 정기 작업 | ShedLock 잠금 이름별 마지막 시작 · 주기 · 늦음 여부 |
| AI 제안 처리 | 제안 종류별 승인 · 거절 · 대기 · 만료, 승인율, 승인까지 걸린 시간 |
| AI 호출 (LangSmith) | 24시간 LLM 호출 · 오류 · 토큰 · 응답 시간 p95, 작업 종류별 토큰, 응답 시간 p50 · p95. **Prometheus**(AI 워커 지표, 모든 매장 합계)라 `매장` 선택과 상관없다. 패널 링크로 LangSmith 프로젝트를 연다 |

| | dev | prod | 내 PC |
|---|---|---|---|
| 켜기 | 비밀 `nansogong/dev` 에 `GRAFANA_DB_PASSWORD` (`openssl rand -hex 24`) → `update.sh` | 스택 업데이트(`EnableMonitoring=true`)가 비밀 `nansogong/prod/grafana-db` 를 만든다 → 앱 배포 → 모니터링 서버 `up.sh` | `.env` 에 `GRAFANA_DB_PASSWORD` → `docker compose --profile monitoring up -d` |
| 계정 만들기 | `update.sh` 때마다 compose `grafana-db-init` 이 `DB_USER` 로 맞춘다 (`CREATEROLE` 필요) | 배포 때마다 앱 서버의 `start.sh` 가 [`grafana-db/init.sh`](grafana-db/init.sh) `aws` 로 RDS 마스터 계정으로 맞춘다 (실패해도 배포는 계속) | compose `grafana-db-init` (monitoring 프로필) |
| DB 주소 | `update.sh` 가 `DB_URL` 로 `GRAFANA_DB_HOST` · `PORT` · `NAME` 을 만든다 | 비밀 `nansogong/prod/grafana-db` 의 `host` · `port` · `dbname` (`up.sh` 가 넘긴다). 보안 그룹 `DbFromMonitoringIngress` 가 모니터링 서버 → RDS 5432 를 연다 | 기본 postgres 컨테이너. 온프레미스 DB 를 보려면 `.env` 에 `GRAFANA_DB_HOST` · `PORT` · `NAME` |

- 계정 · 권한은 [`grafana-db/init.sql`](grafana-db/init.sql) 의 허용 목록대로 **칸 단위**로 준다. 이름 · 전화번호 · 사업자번호 · 주소와 원문 JSON(`payload` · `request_body` · `raw_payload`)은 읽지 못한다. 항상 읽기 전용 트랜잭션이고, 쿼리 하나는 10초로 끊는다
- 상황판에 칸이 더 필요하면 `init.sql` 허용 목록에 추가하고 `update.sh` 를 다시 실행한다 (prod 는 `main` 머지 → 배포). 목록에서 뺀 칸은 다음 실행 때 권한이 사라진다
- 상황판 JSON 은 [`monitoring/grafana/dashboards/nansogong-operations.json`](../monitoring/grafana/dashboards/nansogong-operations.json). 새 정기 작업(`@SchedulerLock`)을 만들면 '정기 작업' 쿼리의 목록에도 추가한다 (없으면 상황판에 안 보인다)
- 정기 작업 시각은 같은 DB 를 쓰는 **어느 서버가 돌려도** 바뀐다. 팀원 PC 의 서버가 같은 온프레미스 DB 를 쓰면 dev 서버의 정기 작업이 멈춰도 "정상"으로 보일 수 있다
- LangSmith 칸을 눌러 실행 추적으로 가려면 상황판 변수 `langsmith_project_url` 에 프로젝트 주소(`https://smith.langchain.com/o/<조직>/projects/p/<프로젝트>`)를 넣는다. 기본값은 LangSmith 첫 화면이라 실행으로 바로 가지 않는다
- `GRAFANA_DB_PASSWORD` 가 없으면 계정 만들기를 건너뛰고 업무 DB 패널만 비어 보인다. 서버 · 화면 · Grafana 는 그대로 뜬다
- AI 워커 지표는 [`ai/app/metrics.py`](../ai/app/metrics.py) 가 포트 9101 로 내보낸다. dev 는 compose 안에서 `ai-worker:9101`, prod 는 앱 서버마다 워커 `9101` 을 모니터링 서버만 읽는다 (보안 그룹 `AppFromMonitoringAiWorkerIngress`). prod 의 AI API 서버(8000) 지표는 읽지 않는다 (포트를 열면 작업 API 도 열린다). 비용은 계산하지 않는다 (LangSmith 에서 본다)
- prod 를 처음 켤 때 순서: ① `main` 머지 ② prod 스택 업데이트 (보안 그룹 규칙 · 비밀 · 역할 권한) ③ 앱 배포 (Actions `deploy-prod` 를 Run workflow, force) → 계정 생성 ④ 모니터링 서버에서 `sudo bash /opt/nansogong/infra/monitoring/up.sh` → Grafana 가 비밀을 읽는다. ③ 전에는 데이터 소스가 로그인 실패로 보인다
- prod 첫 배포는 서버가 Flyway 로 표를 만드는 중에 계정을 맞출 수 있다. 그때 없던 표는 건너뛰고(배포 로그에 "건너뛴 표") 다음 배포 때 채워진다
- dev DB 에 SSL 이 필요하면 비밀 `nansogong/dev` 에 `GRAFANA_DB_SSLMODE` = `require` 를 넣는다 (기본 `disable`)

### 슬랙 알림

Grafana 알림이 문제를 찾으면 슬랙 **비공개 채널**로 보낸다. 규칙 · 보낼 곳은 [`monitoring/grafana/provisioning/alerting/`](../monitoring/grafana/provisioning/alerting/) 에 있다 (화면에서 고칠 수 없다).

| 알림 | 데이터 | 기준 |
|---|---|---|
| 서버 응답 없음 | Prometheus | `nansogong-api` 수집 실패가 2분 넘게 계속 |
| 서버 5xx 비율 높음 | Prometheus | 5분 5xx 비율 5% 초과가 5분 계속 (5분 5xx 3건 미만은 제외) |
| 멈춘 AI 작업 | 업무 DB | 상황판 "AI 작업 실패 · 멈춤" 의 멈춤 기준, 매장별 |
| 처리가 필요한 발주 · 쿠폰 실행 | 업무 DB | 상황판 "발주 · 쿠폰 실행 문제" 의 "처리 필요" 기준, 매장별 |
| 늦은 정기 작업 | 업무 DB | 상황판 "늦은 정기 작업" 과 같은 목록 · 허용 시간, 5분 계속 |

- 같은 알림은 한 메시지로 묶고, 풀리지 않으면 4시간마다 다시 보낸다. 풀리면 "✅ 해결" 메시지를 보낸다
- 메시지에는 환경(`local` · `dev` · `prod`), 매장 번호, 건수, 작업 이름만 넣는다. 매장 이름 · 개인정보는 넣지 않는다
- 상황판 쿼리 기준을 바꾸면 `rules.yml` 의 같은 쿼리도 고친다. 새 정기 작업도 두 곳 모두에 추가한다
- 업무 DB 연결이 실패하면 업무 DB 알림 3개는 직전 상태를 유지한다 (연결 실패는 알리지 않게 했다)

| | dev | prod | 내 PC |
|---|---|---|---|
| 켜기 | 비밀 `nansogong/dev` 에 `SLACK_WEBHOOK_URL` → `update.sh` | 비밀 `nansogong/prod/monitoring` 에 `SLACK_WEBHOOK_URL` → `up.sh` | `docker compose --profile monitoring up -d` |
| 없으면 | 알림이 Grafana 화면(Alerting)에만 보인다 | 같음 | 목업 서버로 보낸다 → http://localhost:8089/__admin/requests |

**Webhook 만들기** (슬랙 워크스페이스에 앱을 추가할 권한 필요): 비공개 채널 만들기 → https://api.slack.com/apps 에서 앱 만들기 → Incoming Webhooks 켜기 → Add New Webhook → 채널 고르기 → 주소 복사

**직접 확인하기 (내 PC)**

1. `docker compose --profile monitoring up -d` → http://localhost:3000 > Alerting > Contact points > `슬랙 운영 알림` > **Test**
2. 목업 서버 기록(http://localhost:8089/__admin/requests)에 `/slack-test` 요청이 왔는지 본다
3. 문제 상황 만들기: `docker compose stop app` → 2분 뒤 "서버 응답 없음", `docker compose start app` → 해결 메시지. 🚨 DB 를 바꿔 확인할 때는 app 의 `DB_URL` 이 **로컬 DB** 인지 먼저 확인한다
4. 실제 슬랙으로 보려면 `.env` 에 테스트 채널의 `SLACK_WEBHOOK_URL` 을 넣고 `docker compose --profile monitoring up -d grafana`

### CloudWatch 알람 → 슬랙 (prod)

prod 스택의 CloudWatch 알람 6개(정상 서버 없음 · 비정상 서버 · 5xx · RDS CPU · RDS 저장 공간 · 실행기 자동 복구)는 SNS 주제 `nansogong-prod-alarms` → **Amazon Q Developer in chat applications**(옛 AWS Chatbot) → 슬랙 비공개 채널로 온다. 모니터링 서버(Grafana)가 꺼져 있어도 온다.

**처음 한 번** (슬랙 워크스페이스에 앱을 추가할 권한 필요)

1. 슬랙: 비공개 채널을 만들고 채널에서 `/invite @Amazon Q`
2. AWS 콘솔 > Amazon Q Developer in chat applications > 채팅 클라이언트 구성 > Slack > 워크스페이스 허용 → 화면의 **워크스페이스 ID** 복사 (`T…`)
3. 슬랙: 채널 이름 우클릭 > 링크 복사 → 주소 끝의 **채널 ID** (`C…`)
4. prod 스택 업데이트: `SlackWorkspaceId` · `SlackChannelId` 입력. 메일도 계속 받으려면 `AlarmEmail` 을 남기고, 슬랙만 쓰려면 비운다

**테스트** (실제 장애 없이 알람 상태만 바꾼다. 다음 평가 때 실제 상태로 돌아오며 해결 메시지가 온다)

```bash
aws cloudwatch set-alarm-state --profile nansogong --region ap-northeast-2 \
  --alarm-name nansogong-prod-unhealthy-host --state-value ALARM --state-reason "슬랙 연동 테스트"
```

- 채널에서 봇으로 AWS 명령을 쓰지 않는다. 가드레일을 `CloudWatchReadOnlyAccess` 로 좁혔다
- dev 에는 CloudWatch 알람이 없다. dev 는 Grafana [슬랙 알림](#슬랙-알림)만 쓴다

## 브라우저 실행기 (Playwright · Chromium)

승인된 주문을 브라우저로 수행하는 서버입니다. 조건 없이 항상 1대를 만듭니다.

| | dev | prod |
|---|---|---|
| 위치 | 기본 VPC 서브넷 (공인 IP 로 밖에 나감, 들어오는 연결은 막힘) | AZ A private 서브넷, ASG 밖 (NAT 로 밖에 나감) |
| 들어옴 | dev 서버 → 10000 | Spring(앱 보안 그룹) → 10000 |
| 나감 | dev 서버 8080 (Spring `/executor/**`) · HTTPS 443 | HTTPS 443 만 (NAT A). Spring 은 외부 ALB `https://<ApiDomainName>/executor/**` |
| DB · Redis | 닿지 않음 | RDS · ElastiCache 보안 그룹에 넣지 않음 |
| 역할 권한 | SSM 접속 · ECR 받기 · 로그 쓰기 (Secrets Manager 없음) | 같음 + 배포 묶음 S3 읽기 |
| 장애 | 수동 재시작 | 시스템 상태 검사 실패 → 자동 복구 알람 `nansogong-prod-executor-recover` |
| 배포 | `dev` 머지 → `ai.yml` 이 이미지 빌드 → SSM 으로 `executor/run.sh` (`DEV_EXECUTOR_INSTANCE_ID`) | `main` 머지 → `deploy-prod.yml` 이 전용 CodeDeploy 배포 그룹 `nansogong-prod-executor` 로 (앱 배포와 따로 → 진행 중인 주문의 브라우저가 꺼지지 않음) |
| 로그 | `/nansogong/dev/executor` | `/nansogong/prod/executor` |

- 실행기는 10000 에서 받고, Spring 은 `SPRING_BASE_URL` 의 `/executor/**` 로 부릅니다 ([ai/README.md 브라우저 실행기](../ai/README.md#브라우저-실행기-executor-462))
  - dev: `http://<dev 서버 사설 IP>:8080` (dev 보안 그룹이 실행기에만 8080 을 연다)
  - prod: `https://<ApiDomainName>` = 외부 ALB. 실행기 EC2(AZ A) → NAT A → ALB 443 으로 돌아 들어온다. 내부 ALB 를 따로 두지 않는다 (월 약 $16 절약)
    - ALB 보안 그룹 443 에 NAT A 고정 IP 추가, 리스너 규칙은 NAT A IP 의 `/executor/*` 만 앱으로 넘기고 나머지 `/executor/*` 는 403
    - WAF 는 같은 조건(`AllowExecutorFromNatA`)을 먼저 허용한다 (결과 보고의 화면 글을 공용 규칙이 오인하지 않게)
    - 🚨 NAT A 는 AZ A 앱 서버도 같이 쓴다. IP 만 믿지 않고 Spring 이 `X-Command-Token` 을 확인한다
- Spring · AI 워커는 `EXECUTOR_BASE_URL` 로 실행기를 부릅니다 (#408 · #555, 값은 [비밀값 목록](secrets/README.md))
- 이미지: ECR `nansogong-executor`, 태그 `exec-<지문>` (`executor/image-tag.sh`, `ai/Dockerfile.executor` 와 그 COPY 대상만으로 만든다). 프롬프트 · 그래프만 바뀐 AI 배포는 실행기를 다시 띄우지 않는다
- `executor/run.sh` 는 같은 이미지 · 같은 설정으로 떠 있으면 그대로 둔다. 바뀌었으면 처리 중인 명령을 최대 40초 기다려 끄고 새로 띄운 뒤 `/health` 를 확인한다
- 설정은 스택이 만든 `/etc/nansogong/infra.env` (`SPRING_BASE_URL` · 쇼핑몰 주소 · 포트 · 로그 그룹, 비밀값 없음)
  - 🚨 UserData 라서 EC2 를 처음 켤 때 한 번만 쓴다. 스택 입력(쇼핑몰 주소 등)을 바꾼 뒤에는 Session Manager 로 파일을 고치고 `sudo bash /opt/nansogong/executor-deploy/run.sh <태그>`(prod) 를 다시 실행하거나, EC2 를 다시 만든다
- 메타데이터(IMDS) hop limit 1 은 **실행기 EC2 에만** 겁니다. 호스트만 IAM 역할을 쓸 수 있고, 컨테이너(브라우저) 안에서는 못 씁니다. 브라우저가 뚫려도 IAM 키가 새지 않습니다
  - 컨테이너를 `--network host` 로 띄우지 않습니다 (hop limit 이 소용없어집니다)
- 쇼핑몰 쿠키 · 연결 토큰은 실행기에 보관하지 않습니다. 명령마다 Spring `/executor/commands/{id}/mall-session` 에서 받고, 명령이 끝나면 브라우저 임시 파일을 지웁니다 (#465, [architecture.md](../docs/rules/architecture.md#미정-사항))
- 접속: 스택 출력 `ExecutorInstanceId` 로 [Session Manager](#prod-서버-접속-내-pc-의-aws-cli--ssm)

## 로그 검색 (OpenSearch Dashboards)

컨테이너 로그 → CloudWatch Logs → Lambda(구독 필터) → OpenSearch → Dashboards 에서 문자 로그를 검색한다.

| | dev | prod |
|---|---|---|
| CloudWatch 로그 그룹 | `/nansogong/dev` (app · web · ai-api · ai-worker · ai-setup, 7일) | `/nansogong/prod/api` (서버마다 스트림 `<호스트>` · `<호스트>-ai-api` · `-ai-worker` · `-ai-setup`, 14일) |
| 켜기 | 비밀 `nansogong/dev/opensearch` 를 만들고 dev 스택 `EnableOpenSearch=true` | 비밀 `nansogong/prod/opensearch` 를 만들고 prod 스택 `EnableOpenSearch=true` + `OpenSearchAllowedCidr` |
| 접속 | 스택 출력 `OpenSearchDashboardsUrl` (HTTPS, `AllowedCidr` 의 IP 만) | 같다 (`OpenSearchAllowedCidr` 의 IP 만) |
| 만드는 시간 | 15~30분 | 같다 |

처음 한 번 (도메인이 만들어진 뒤)
1. `OpenSearchDashboardsUrl` 에 `admin` / `OPENSEARCH_MASTER_PASSWORD` 로 로그인
2. 메뉴 **Security > Roles > all_access > Mapped users > Manage mapping** → **Backend roles** 에 스택 출력 `LogShipperRoleArn` → **Map**. 이것을 하기 전의 로그는 OpenSearch 에 들어오지 않는다 (CloudWatch 에는 남는다)
3. **Dashboards Management > Index patterns > Create**: `logs-*`, 시간 필드 `@timestamp`
4. **Discover** 에서 검색. 예: `level:ERROR`, `logStream:app and message:*Exception*`

- 🚨 dev 는 순서가 중요하다: **dev 스택 업데이트(로그 그룹 · 권한) → 이 변경 머지 → `update.sh`**. 거꾸로 하면 컨테이너가 로그를 보낼 곳이 없어 뜨지 않는다
- 로그가 안 들어오면 CloudWatch 로그 그룹 `/aws/lambda/<스택 이름>-LogShipperFunction-…` 에서 오류를 본다 (403 이면 2번 연결을 안 한 것)
- 🚨 dev 는 `DEBUG` 로그라 SQL 과 AI 요청 · 응답 문장까지 검색된다. 개인정보를 로그에 남기지 않는 규칙(AGENTS.md 4-1)을 그대로 지킨다
- 오래된 인덱스는 자동으로 지우지 않는다 (디스크 10GB). 가득 차면 Discover 가 아니라 **Index Management** 에서 오래된 `logs-*` 인덱스를 지운다

## prod 서버 접속 (내 PC 의 AWS CLI + SSM)

prod 서버는 private 서브넷에 있고 SSH(22)를 열지 않는다. 내 PC 의 **WSL Ubuntu** 에서 SSM 으로 접속하거나 포트를 연결(포트 포워딩)한다. 아래 명령은 모두 Ubuntu 터미널(bash) 기준이다.

권한은 세 가지로 나눈다. 액세스 키가 새어 나가도 구글 OTP 가 없으면 아무것도 못 한다.

| 대상 | 권한 | OTP |
|---|---|---|
| 내 IAM 사용자 | 콘솔 로그인 + CLI 액세스 키 | 콘솔 로그인 · 역할을 맡을 때 |
| 역할 `nansogong-operator` (계정에 하나) | SSM 접속 · 포트 포워딩, 서버 목록 · 스택 출력 보기 | 맡을 때 필수 |
| 내 사용자의 인라인 정책 `deny-without-mfa` | OTP 없이 키만으로 부르는 요청은 모두 거절 (역할 맡기 제외) | — |

처음 한 번 (계정에 한 번: 역할. 사람마다: 나머지)
1. Ubuntu 에 [AWS CLI v2](https://docs.aws.amazon.com/cli/latest/userguide/getting-started-install.html) 와 [Session Manager 플러그인](https://docs.aws.amazon.com/systems-manager/latest/userguide/session-manager-working-with-install-plugin.html) 설치 (x86_64)

   ```bash
   sudo apt update && sudo apt install -y unzip curl
   curl "https://awscli.amazonaws.com/awscli-exe-linux-x86_64.zip" -o awscliv2.zip
   unzip -q awscliv2.zip && sudo ./aws/install && rm -rf awscliv2.zip aws
   curl "https://s3.amazonaws.com/session-manager-downloads/plugin/latest/ubuntu_64bit/session-manager-plugin.deb" -o smp.deb
   sudo dpkg -i smp.deb && rm smp.deb
   aws --version && session-manager-plugin --version
   ```

2. IAM > 사용자 > 내 사용자 > 보안 자격 증명 > **MFA 디바이스 할당**: 이름 `google-otp`, 인증 관리자 앱(Google OTP). 다시 로그인해서 OTP 를 묻는지 확인한다
3. (계정에 한 번) IAM > 역할 > 역할 생성 > **AWS 계정 · 이 계정 · MFA 필요** 체크 > 이름 `nansogong-operator` → 인라인 정책 `ssm-access` (아래 JSON)
4. 내 사용자 > 보안 자격 증명 > **액세스 키 만들기** (사용 사례 CLI) → 창을 닫기 전에 `aws configure --profile nansogong-base` (리전 `ap-northeast-2`). 마지막에 "AWS skills · MCP server" 설정을 물으면 `n`
   - 🚨 액세스 키는 저장소 · 채팅 · 메신저에 올리지 않는다
5. 내 사용자에 인라인 정책 `deny-without-mfa` (아래 JSON). 붙인 뒤 콘솔이 평소처럼 열리는지 확인한다
6. OTP 로 역할을 맡는 프로필 (`<계정ID>` 는 콘솔 오른쪽 위 12자리)

   ```bash
   aws configure set source_profile nansogong-base --profile nansogong
   aws configure set role_arn arn:aws:iam::<계정ID>:role/nansogong-operator --profile nansogong
   aws configure set mfa_serial arn:aws:iam::<계정ID>:mfa/google-otp --profile nansogong
   aws configure set region ap-northeast-2 --profile nansogong
   ```

7. 확인
   - `aws ec2 describe-instances --profile nansogong-base` → `explicit deny` 가 나와야 정상 (키만으로는 막힘)
   - `aws sts get-caller-identity --profile nansogong` → OTP 6자리 입력 → `assumed-role/nansogong-operator/...` 이면 성공 (1시간 동안 다시 묻지 않는다)

<details>
<summary>역할 nansogong-operator 의 인라인 정책 ssm-access</summary>

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "StartSessionAndPortForward",
      "Effect": "Allow",
      "Action": "ssm:StartSession",
      "Resource": [
        "arn:aws:ec2:ap-northeast-2:<계정ID>:instance/*",
        "arn:aws:ssm:ap-northeast-2::document/AWS-StartPortForwardingSession",
        "arn:aws:ssm:ap-northeast-2::document/AWS-StartPortForwardingSessionToRemoteHost",
        "arn:aws:ssm:ap-northeast-2:<계정ID>:document/SSM-SessionManagerRunShell"
      ]
    },
    {
      "Sid": "EndOwnSessions",
      "Effect": "Allow",
      "Action": ["ssm:TerminateSession", "ssm:ResumeSession"],
      "Resource": "arn:aws:ssm:ap-northeast-2:*:session/*"
    },
    {
      "Sid": "ReadOnlyLookups",
      "Effect": "Allow",
      "Action": [
        "ec2:DescribeInstances",
        "ssm:DescribeInstanceInformation",
        "ssm:DescribeSessions",
        "ssm:GetConnectionStatus",
        "cloudformation:DescribeStacks"
      ],
      "Resource": "*"
    }
  ]
}
```
</details>

<details>
<summary>내 사용자의 인라인 정책 deny-without-mfa</summary>

```json
{
  "Version": "2012-10-17",
  "Statement": [
    {
      "Sid": "DenyAllWithoutMfa",
      "Effect": "Deny",
      "NotAction": ["sts:AssumeRole", "sts:GetSessionToken", "iam:GetUser", "iam:ListMFADevices"],
      "Resource": "*",
      "Condition": {
        "BoolIfExists": {
          "aws:MultiFactorAuthPresent": "false",
          "aws:ViaAWSService": "false"
        }
      }
    }
  ]
}
```

- `aws:ViaAWSService`: CloudFormation 처럼 AWS 서비스가 나 대신 부르는 요청은 막지 않는다 (스택 생성용)
- 🚨 휴대폰을 잃어버리면 콘솔에도 못 들어간다. 루트 계정(이메일)으로 로그인해 MFA 를 해제한다
</details>

쓸 때마다: Ubuntu 터미널에서 `export AWS_PROFILE=nansogong` 를 먼저 실행한다 (늘 쓰려면 `~/.bashrc` 에 넣는다). 그 터미널의 아래 명령은 모두 OTP 역할로 실행되고, 첫 명령에서 OTP 를 묻는다. 🚨 `~/.aws` 는 `chmod 700`, 안의 파일은 `chmod 600`

| 하고 싶은 것 | 명령 (Ubuntu) |
|---|---|
| 앱 서버 셸 | `aws ssm start-session --target <앱 서버 인스턴스 ID>` |
| prod Grafana | 스택 출력 `GrafanaPortForward` 명령 → http://localhost:3000 |
| 앱 서버 8080 (actuator 등) | `aws ssm start-session --target <앱 서버 ID> --document-name AWS-StartPortForwardingSession --parameters "portNumber=8080,localPortNumber=18080"` → http://localhost:18080/actuator/health |
| RDS 를 내 PC DB 도구로 | `aws ssm start-session --target <앱 서버 ID> --document-name AWS-StartPortForwardingSessionToRemoteHost --parameters "host=<스택 출력 DbEndpoint>,portNumber=5432,localPortNumber=15432"` → `localhost:15432` (계정은 비밀 `nansogong/prod/db`) |

- 인스턴스 ID 는 EC2 > 인스턴스 `nansogong-prod-api` 에서 본다 (Auto Scaling 이 교체하면 바뀐다)
- `Waiting for connections...` 가 나오면 연결된 것이다. 명령을 실행한 창을 닫거나 `Ctrl + C` 하면 연결이 끊긴다
- dev EC2 에도 같은 방법으로 붙는다 (예: `portNumber=3000,localPortNumber=13000` → http://localhost:13000 의 dev Grafana)
- 포트 포워딩 주소(localhost)는 Windows 브라우저에서 그대로 연다 (WSL 2 가 localhost 포트를 Windows 로 넘겨 준다). 안 열리면 Ubuntu 의 `hostname -I` 첫 IP 로 연다
- 🚨 RDS 포트 포워딩은 운영 DB 에 바로 붙는다. 표 구조는 Flyway 만 바꾼다 (손으로 고치지 않는다)

## 데이터 암호화 키 (prod, KMS)

- 고객 관리형 키 `alias/nansogong-prod-data` 하나로 RDS · ElastiCache · DB 비밀(`nansogong/prod/db`) · OpenSearch 를 암호화한다. 1년마다 자동 교체
- EBS · S3 · CloudWatch Logs · 콘솔에서 만든 비밀(`nansogong/prod` 등)은 AWS 관리형 키(무료) 그대로다
- 🚨 키는 스택을 지워도 남는다 (최종 RDS 스냅숏 복원에 필요). 정리할 때 스냅숏을 먼저 지우고 키를 "삭제 예약" 한다
- prod 를 다시 만들 때마다 새 키가 생긴다 (남은 키마다 월 $1)
- 별칭(`alias/nansogong-prod-data`)은 스택과 함께 지워진다. 남은 키는 키 ID 로 찾는다. 어느 스냅숏이 어느 키를 쓰는지는 `aws rds describe-db-snapshots --query "DBSnapshots[].[DBSnapshotIdentifier,KmsKeyId]"` 로 본다

## 스냅숏에서 복원 (prod)

스택을 지울 때 남은 RDS 스냅숏(최종 · 수동)으로 새 prod 를 시작한다. 스택 파라미터 `DbSnapshotIdentifier` 에 스냅숏 이름을 넣으면 빈 DB 대신 그 스냅숏에서 복원한다.

1. 스냅숏 이름 확인: RDS > 스냅숏 (예 `nansogong-prod-rehearsal-20261201`). 상태가 사용 가능인지 본다
2. 그 스냅숏의 KMS 키가 **사용 가능(Enabled)** 인지 확인한다. 복원된 DB 는 새 스택의 키가 아니라 **스냅숏의 키**를 계속 쓴다
3. [prod 만들기](#prod-만들기-약-12시간) 2번에서 `DbSnapshotIdentifier` 에 이름을 넣는다. `DbEngineVersion` 은 스냅숏 버전 이상, `DbAllocatedStorage` 는 스냅숏 용량 이상이어야 한다
4. 첫 배포 때 Flyway 가 스냅숏 이후의 마이그레이션만 이어서 적용하고, `ai` 스키마 · `ai_app` 계정은 `init.sh aws` 가 새 `AI_DB_PASSWORD` 로 다시 맞춘다. 데모 데이터는 넣지 않는다

- DB 이름 · 마스터 계정 이름 · 암호화는 스냅숏에서 물려받는다. 마스터 비밀번호는 새 비밀 `nansogong/prod/db` 값으로 바뀐다 (서버 설정은 그대로)
- 🚨 `DbSnapshotIdentifier` 는 스택을 **처음 만들 때만** 정한다. 만든 뒤에 바꾸거나 비우면 DB 교체가 필요해지는데, DB 이름(`nansogong-prod`)이 고정이라 업데이트가 실패한다. 스택 업데이트 때는 이전 값을 그대로 둔다
- 🚨 복원에 쓴 스냅숏의 KMS 키를 지우면 그 DB 를 쓸 수 없다. 이 스택을 지울 때까지 남긴다

## 지우기 (🚨 남겨 두면 계속 과금)

1. prod: S3 > `WEB_BUCKET` · `ARTIFACT_BUCKET` 버킷을 각각 **비우기**
2. CloudFormation 에서 `nansogong-prod` 스택 **삭제** (`DELETE_COMPLETE` 까지 20~30분)
3. dev: `nansogong-dev` 삭제 (고정 IP 도 함께 반납)
4. 다 끝났으면 `nansogong-shared` 삭제 (ECR 이미지 · 예산 알림 · 빌드 역할 · OIDC 공급자). dev · prod 스택이 남아 있으면 Export 를 쓰는 중이라 삭제가 거절된다
5. 직접 지울 것
   - RDS 최종 스냅숏(`DeletionPolicy: Snapshot`): RDS > 스냅숏 (남기면 월 소액)
   - KMS 키(Retain, 별칭은 스택과 함께 지워짐): 그 키를 쓰는 스냅숏을 모두 지운 뒤 KMS > 고객 관리형 키 > **키 삭제 예약** (7~30일 대기). 스냅숏을 남겨 다시 복원할 거면 키도 남긴다
   - Secrets Manager 비밀(`nansogong/dev`, `nansogong/prod`): 작업 > 보안 암호 삭제 (7~30일 대기 후 삭제)
   - ACM 인증서 2개 (서울 · 버지니아 각각), S3 의 `cf-templates-...` 버킷 (비우기 후 삭제)
6. 며칠 뒤 결제 콘솔(Billing > Bills)에서 남은 과금 항목이 없는지 확인

## 주의

- 서버 이미지는 **arm64(Graviton)** 입니다. Actions 가 만든 이미지만 배포하고, 내 PC 에서 만든 이미지(amd64)는 올리지 않는다
- 테이블은 Flyway 가 만든다. RDS 에서 손으로 표를 만들거나 고치지 않는다 (dev · prod 구조가 달라진다)
- 비밀값을 바꾸면 다시 배포해야 반영된다 (prod: Actions 의 `deploy-prod` 를 Run workflow / dev: `update.sh`)
- IAM 역할 권한을 바꿀 때는 콘솔에서 직접 고치지 말고 템플릿을 고친 뒤 스택 **업데이트**(현재 템플릿 교체 → 파일 업로드)로 반영한다. 직접 고치면 다음 업데이트 때 템플릿 내용으로 되돌아간다
- ASG 헬스체크는 EC2 기준입니다. 첫 배포 전에는 서버 컨테이너가 없어서 ALB 헬스체크가 실패하는데, ELB 기준이면 ASG 가 EC2 를 계속 갈아 끼우기 때문 (`prod.yml` 주석)
- ALB 는 CloudFront 에서 오는 요청만 받는다 (보안 그룹 = CloudFront 관리형 접두사 목록). `api.<도메인>` 으로 직접 접속하면 연결되지 않는 것이 정상
- POS · 거래처 · 마이데이터는 MVP 에서 목업이다. prod 에서 목업(WireMock)을 어디에 띄울지는 아직 정하지 않았다 → 정한 뒤 `POS_BASE_URL` 등을 `nansogong/prod` 에 넣는다 (넣지 않으면 서버가 뜨지 않는다)
- prod 의 Prometheus · Grafana 는 `EnableMonitoring=true` 일 때만 생긴다. 알람 · 로그는 CloudWatch 로 본다
- prod 는 `deploy-prod.yml` 하나가 배포한다 (서버 · AI · 화면, 승인 1번). 항상 **main 최신 커밋**을 쓰고, 순서는 서버 · AI → 화면이다
  - GitHub 배포 기록(Environments > prod 의 `deploy:servers` · `deploy:web`, 마지막 성공)의 지문과 비교해서 바뀐 쪽만 배포한다. 화면만 바꾼 머지는 CodeDeploy 없이 화면만 올린다
  - 서버 · AI 는 이미지 짝(`backend` · `ai` 폴더 지문)이 ECR 에 생길 때까지 최대 30분 기다린 뒤 승인을 받는다. 화면은 승인 전에 lint · build 를 해 두고 승인 뒤 올리기만 한다
  - 승인을 기다리는 동안 main 에 새 서버 · 화면 코드가 들어오면 그 실행은 건너뛰고 새 실행이 배포한다
  - 화면 지문에는 `deploy-prod.yml` 도 들어간다 (빌드 환경변수 `VITE_*` 가 그 안에 있다). 그것만 바꿔도 화면이 다시 배포된다
  - Run workflow(force) 는 기록과 상관없이 모두 다시 배포한다 (비밀값을 바꾼 뒤, prod 스택을 다시 만든 뒤)
  - 🚨 CodeDeploy 콘솔로 급히 되돌린 것은 GitHub 배포 기록에 남지 않는다. 그 뒤 화면만 바꾼 머지는 서버를 다시 배포하지 않으므로, 콘솔 롤백 뒤에는 반드시 revert 를 머지한다
  - 30분 안에 이미지가 생기지 않으면: main 의 `backend` · `ai` 워크플로 실패(테스트 · 빌드)를 확인한다. 워크플로가 돌지 않았다면(ECR 정리 규칙으로 오래된 이미지가 지워진 경우) 그 워크플로를 main 으로 Run workflow 한 뒤 `deploy-prod` 를 다시 실행한다
- 🔁 prod 롤백: 문제 커밋을 `git revert` 해서 main 에 머지한다 (서버 · AI · 화면 모두, README 핫픽스 흐름). 예전 실행을 Re-run 해도 main 최신이 배포되므로 롤백이 아니다
  - 급할 때: CodeDeploy > 배포 에서 예전 성공 배포(설명에 `api tree-… ai tree-…`)의 개정으로 다시 배포 → 몇 분 안에 돌아간다. 🚨 곧바로 revert 도 머지한다. 안 하면 다음 배포가 문제 버전을 다시 깐다
  - ai 스키마 표 변경은 롤백해도 되돌아가지 않는다
- AI 작업 저장소 준비(계정 · 스키마 · 표) 실패는 CodeDeploy 배포 상세의 ApplicationStart 로그와 CloudWatch `/nansogong/prod/api` 의 `<호스트>-ai-setup` 스트림에서 본다
- 🚨 AI 를 넣기 전 버전으로 롤백되면 그 버전의 스크립트는 AI 컨테이너를 모르므로 `nansogong-ai-api` · `nansogong-ai-worker` 가 남는다. 앱 서버에 접속해서 `docker rm -f nansogong-ai-api nansogong-ai-worker` 로 지운다
- t4g.medium(4GB) 한 대에 서버(JVM) · AI API(256MB 제한) · AI 워커(384MB 제한)가 함께 뜬다. `InstanceType` 을 바꾸면 스택 업데이트 뒤 인스턴스 새로 고침으로 교체한다
