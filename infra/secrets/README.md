# 서버 비밀값 (Secrets Manager) — 콘솔에서 넣기

서버가 읽는 API 키 · JWT 키 등은 환경마다 비밀 1개에 JSON 으로 담습니다.

| 환경 | 비밀 이름 | 붙여넣을 틀 |
|---|---|---|
| dev | `nansogong/dev` | [`dev.example.json`](dev.example.json) |
| prod | `nansogong/prod` | [`prod.example.json`](prod.example.json) |

🚨 이 폴더의 파일에 진짜 값을 적어서 커밋하지 않습니다. 틀만 복사해서 콘솔에 붙여넣습니다.

## 처음 만들기

1. 콘솔 오른쪽 위 리전이 **서울(ap-northeast-2)** 인지 확인
2. 랜덤 값 만들기: 콘솔 위쪽 `>_` 아이콘(CloudShell) → `openssl rand -base64 48` (JWT_SECRET), `openssl rand -base64 32` (CREDENTIAL_ENCRYPTION_KEY)
3. Secrets Manager > **새 보안 암호 저장** > **다른 유형의 보안 암호** > **일반 텍스트** 탭
4. 틀 파일 내용을 붙여넣고 `<...>` 를 진짜 값으로 바꾼다 (**키/값** 탭으로 바꿔 보면 칸별로 확인할 수 있다)
5. 다음 > 보안 암호 이름 `nansogong/dev` (또는 `nansogong/prod`), 태그 `Environment` = `dev` / `prod` → 다음 > 자동 교체는 끔 → 저장

## 값 바꾸기 · 키 추가

보안 암호 상세 > **보안 암호 값 검색** > **편집** → 키/값 탭에서 고치거나 **행 추가**.
바꾼 뒤에는 다시 배포해야 반영됩니다 (dev: EC2 에서 `bash /opt/nansogong/infra/dev/update.sh` / prod: Actions 의 `deploy-prod` Re-run).

## 키 목록

| 키 | dev | prod | 설명 |
|---|---|---|---|
| `JWT_SECRET` | 필수 | 필수 | 로그인 토큰 서명 키 (`openssl rand -base64 48`) |
| `CREDENTIAL_ENCRYPTION_KEY` | 필수 | 필수 | 연동 인증 정보 암호화 키 (`openssl rand -base64 32`) |
| `ANTHROPIC_API_KEY` | 필수 | 필수 | AI 호출 |
| `DB_URL` · `DB_USER` · `DB_PASSWORD` | 필수 (팀 공용 온프레미스 DB) | 넣지 않음 (prod 스택이 RDS 를 연결) | 예: `jdbc:postgresql://<DB 주소>:<포트>/nansogong`. 🚨 `localhost` 금지 (EC2 자신을 가리킨다). 비밀번호에 `$` · `#` · 공백 · 따옴표를 쓰지 않는다 (`.env` 로 옮길 때 깨진다). AI 워커를 띄우면 `DB_USER` 로 `ai_app` 계정 · `ai` 스키마를 만들므로 `CREATEROLE` 권한이 필요하다 |
| `POS_BASE_URL` · `SUPPLIER_BASE_URL` · `MYDATA_BASE_URL` | 넣지 않음 (compose 에 들어 있음) | 필수 (없으면 서버가 뜨지 않는다) | 목업 주소 |
| `MALL_CONNECT_CLIENT_SECRET` | 쇼핑몰 연결을 쓸 때 필수 (없으면 연결만 503) | 쇼핑몰 연결을 쓸 때 필수 (없으면 연결만 503) | 데모 쇼핑몰과 나눠 가진 비밀값 (#465, `openssl rand -base64 32`). Vercel 두 프로젝트의 `NANSOGONG_CLIENT_SECRET` 과 같은 값 ([demo-mall/README.md 배포](../../demo-mall/README.md#배포-vercel)) |
| `MALL_CONNECT_REDIRECT_BASE_URL` | 쇼핑몰 연결을 쓸 때 필수 (없으면 연결만 503) | 쇼핑몰 연결을 쓸 때 필수 | 화면 주소 (`CORS_ALLOWED_ORIGINS` 와 같은 Origin, 끝의 `/` 제외). 쇼핑몰 `NANSOGONG_REDIRECT_URIS` 에 `{이 주소}/settings/integrations/malls/{saebyeok,hanbaguni}/callback` 을 넣는다 |
| `SAEBYEOK_MALL_BASE_URL` · `HANBAGUNI_MALL_BASE_URL` | 넣지 않음 (compose 에 배포 주소가 들어 있음) | 선택 (없으면 localhost 로 연결 화면을 열어 쓸 수 없다) | 데모 쇼핑몰 배포 주소 |
| `SHOP_BASE_URL` | 넣지 않음 (compose 에 들어 있음) | 선택 (없으면 쇼핑몰 거래처 발주 제안의 상품 확인이 조회 오류로 끝난다) | 목업 쇼핑몰 주소 (`…/shop/v1`). prod 는 목업 서버가 없어 데모 쇼핑몰 조회 API `https://saebyeok-mall-lilac.vercel.app/shop/v1` 을 넣는다 ([demo-mall README](../../demo-mall/README.md#상품-조회-api-shopv1)) |
| `SENS_SERVICE_ID` · `SENS_ACCESS_KEY` · `SENS_SECRET_KEY` · `SENS_FROM` | 실제 SMS 사용 시 필수 | 실제 SMS 사용 시 필수 | SENS 서비스 ID·NCP 인증키·등록 발신번호. 앱 컨테이너에도 환경변수 전달 필요 |
| `AUTH_COOKIE_SECURE` · `AUTH_COOKIE_SAME_SITE` | 현재 HTTP `false` · `Lax` | HTTPS `true` · `None` | `None`은 `Secure=true` 필수 ([로그인 유지](../../docs/rules/backend.md#로그인-유지--서버-로그아웃)) |
| `CORS_ALLOWED_ORIGINS` | 프록시로 여는 실제 화면 Origin 필수 | 필수 `https://<도메인>` | scheme·host·port를 정확히 지정. 여러 개는 쉼표 구분, 끝의 `/` 제외 |
| `INTERNAL_API_TOKEN` | AI 워커를 띄울 때 필수 | 필수 (없으면 서버가 뜨지 않는다) | Python 워커 → Spring 내부 API(`/internal/**`, `X-Internal-Token`) 토큰 (`openssl rand -base64 48`, dev 와 prod 는 다른 값). dev 는 없으면 `/internal/**` 만 401 |
| `TOSSPLACE_WEBHOOK_SECRET` | 토스 웹훅을 받을 때 필수 (없으면 웹훅만 503) | 토스 웹훅을 받을 때 필수 (없으면 웹훅만 503) | 토스플레이스 웹훅 서명 secret (#353). 토스 개발자센터 > 내 애플리케이션 > 웹훅 설정의 "서명 정보(Secret Key)". 앱 키와 다른 값이다 |
| `GRAFANA_ADMIN_PASSWORD` | 필수 (없으면 dev 배포가 멈춘다) | `nansogong/prod` 가 아니라 **별도 비밀 `nansogong/prod/monitoring`** (`prod-monitoring.example.json`) | Grafana `admin` 비밀번호 (`openssl rand -hex 16`) |
| `GRAFANA_DB_PASSWORD` | 선택 (없으면 운영 현황 상황판의 업무 DB 패널만 비어 보인다) | 넣지 않음 (prod 스택이 비밀 `nansogong/prod/grafana-db` 를 자동으로 만든다) | Grafana 읽기 전용 DB 계정 `grafana_ro` 의 비밀번호 (`openssl rand -hex 24`, 영문 · 숫자만). 계정은 `update.sh` 때 compose `grafana-db-init` 이 만든다 ([infra/README.md 운영 현황 상황판](../README.md#운영-현황-상황판)). `GRAFANA_DB_HOST` · `PORT` · `NAME` 은 넣지 않는다 (`update.sh` 가 `DB_URL` 로 만든다) |
| `SLACK_WEBHOOK_URL` | 선택 (없으면 슬랙 알림을 보내지 않는다) | 선택. `nansogong/prod` 가 아니라 **별도 비밀 `nansogong/prod/monitoring`** | Grafana 알림을 보낼 슬랙 비공개 채널의 Incoming Webhook 주소 ([infra/README.md 슬랙 알림](../README.md#슬랙-알림)). 주소만 알면 누구나 채널에 글을 쓸 수 있으니 비밀로 다룬다 |
| `OPENSEARCH_MASTER_PASSWORD` | `EnableOpenSearch=true` 일 때 **별도 비밀 `nansogong/dev/opensearch`** (`dev-opensearch.example.json`) | `EnableOpenSearch=true` 일 때 **별도 비밀 `nansogong/prod/opensearch`** (`prod-opensearch.example.json`) | OpenSearch Dashboards `admin` 비밀번호. 스택을 만들 때 CloudFormation 이 읽는다 (서버는 읽지 않는다). 대문자 · 소문자 · 숫자 · 특수문자 모두 필요: `echo "Os-$(openssl rand -hex 12)A"` |
| `AI_SERVICE_TOKEN` | AI 워커를 띄울 때 필수 | 필수 (없으면 서버가 뜨지 않는다) | Spring → AI 서비스(ai-api) 작업 API 토큰 (`openssl rand -base64 48`). 🚨 `INTERNAL_API_TOKEN` 과 다른 값 (방향별 토큰). Spring(app) · ai-api 가 같은 값을 쓴다 |
| `AI_DB_PASSWORD` | AI 워커를 띄울 때 필수 (없으면 워커만 뜨지 않는다) | 필수 (없으면 배포가 실패하고 롤백된다) | AI 작업 저장소(ai 스키마) 전용 계정 `ai_app` 의 비밀번호. 🚨 주소에 그대로 들어가므로 영문 · 숫자만: `openssl rand -hex 24`. 계정 · 스키마는 배포 때 자동으로 만든다 (dev: compose 의 `ai-db-init`, prod: `infra/ai-db/init.sh aws`) |
| `AI_DATABASE_URL` · `AI_SERVICE_URL` | 넣지 않음 | 넣지 않음 | 배포 스크립트가 만든다 (dev: `infra/dev/update.sh`, prod: `infra/codedeploy/scripts/start.sh`). 작업 저장소 주소 = 서버 DB 주소 + `ai_app` + `AI_DB_PASSWORD`. AI 서비스 주소 = dev `http://ai-api:8000`, prod `http://nansogong-ai-api:8000` |
| `LANGSMITH_TRACING` · `LANGSMITH_API_KEY` · `LANGSMITH_PROJECT` | 선택 (프로젝트 `nansogong-dev`) | 선택 (프로젝트 `nansogong-prod`) | AI 워커의 LangSmith 추적. 켜려면 `LANGSMITH_TRACING=true` + 키. 넣지 않으면 추적하지 않는다. 🚨 키는 워크스페이스 단위로 만든다. 조직 단위 서비스 키는 작업은 성공한 채 추적만 조용히 빠진다 ([ai/README.md 환경변수 표](../../ai/README.md#실행-명령)) |
| `EXECUTOR_BASE_URL` | 필수 (`http://<dev 스택 출력 ExecutorPrivateIp>:10000`) | 필수 (`http://<prod 스택 출력 ExecutorPrivateIp>:10000`) | 브라우저 실행기 주소 (`ai/executor`). Spring 이 쇼핑몰 주문서 명령을 보내고(#408) AI 워커가 브라우저 도구를 부른다(주문서 만들기 작업, #40). 실행기만 이 주소로 받고 바깥에는 열지 않는다. 배포 스크립트(dev `infra/dev/update.sh` · prod `infra/codedeploy/scripts/start.sh`)가 Spring · 워커에 넘긴다. 바꾸면 dev 는 다음 `update.sh`, prod 는 다음 배포부터. 실행기 EC2 를 다시 만들면 사설 IP 가 바뀌므로 이 값도 고친다. 없을 때 Spring 동작은 [주문서 만들기](../../docs/rules/domain.md#온라인-쇼핑몰-주문-대기--주문서). 워커는 뜨지만 주문서 만들기 작업만 `FAILED`(`EXECUTOR_NOT_CONFIGURED`) |
| `EXECUTOR_PORT` · `EXECUTOR_WORK_DIR` | 넣지 않음 | 넣지 않음 | 브라우저 실행기 컨테이너 설정 (`ai/executor/serve.py`, 기본 10000 · 임시 폴더). 비밀값은 아니다. 실행기는 이 밖에 `SPRING_BASE_URL` · `SAEBYEOK_MALL_BASE_URL` · `HANBAGUNI_MALL_BASE_URL` 을 읽고, 공용 비밀값(`INTERNAL_API_TOKEN` 등)은 받지 않는다. 실행기 EC2 는 스택이 만든 `/etc/nansogong/infra.env` 로 받는다 ([infra/README.md 브라우저 실행기](../README.md#브라우저-실행기-playwright--chromium)) |
| `AI_PROVIDER` · `OPENAI_API_KEY` · `OPENAI_MODEL` | 넣지 않음 (내 PC 테스트 전용) | 넣지 않음 | AI 워커를 OpenAI 로 돌릴 때만 (`ai/README.md`). 없으면 기본 Claude |
| `AI_MODEL` · `DATA_GO_KR_SERVICE_KEY` · `VERIFICATION_MODE` | 선택 | 선택 | 필요할 때만 행 추가 |
| `FORECAST_MODEL_VERSION` | 선택 | 선택 | 발주 · 재고 · 예상 매출이 읽는 수요 예측 버전. 없으면 데모 데이터 버전 `demo-seasonal-v1`. 🚨 `lgbm-v2` 는 그 환경의 `demand_forecast` 에 `model_version = 'lgbm-v2'` 행이 예측할 매장마다 있는지 확인한 뒤에만 넣는다 (먼저 넣으면 예측이 비어 보인다, [AI 규칙 수요 예측](../../docs/rules/ai.md#수요-예측)). 바꾸는 순서: AI 서비스를 띄운다 → 과거 기준일 백필(`AgentForecastBackfillJob`, 서버 시작 1분 뒤 한 번에)이 매장마다 91일 치를 채운다 (데모 매장 3곳이면 몇 분) → 값을 넣는다 → 서버를 다시 띄워 재고 기준을 다시 계산한다 (재고 부족 기준의 예측 오차 표본, #327) |
| `KAKAO_BASE_URL` · `KAKAO_REST_API_KEY` | 실제 날씨 연동 시 설정 | 실제 날씨 연동 시 설정 | 주소 `https://dapi.kakao.com`, 카카오 REST API 키. JavaScript 키·Admin 키는 사용하지 않음 |
| `KMA_BASE_URL` · `KMA_SERVICE_KEY` | 실제 날씨 연동 시 설정 | 실제 날씨 연동 시 설정 | 주소 `https://apis.data.go.kr/1360000/VilageFcstInfoService_2.0`, 일반 인증키 원본(Decoding). 기존 국세청 `DATA_GO_KR_SERVICE_KEY`와 분리 |
| `HOLIDAY_BASE_URL` | 실제 공휴일 연동 시 설정 | 실제 공휴일 연동 시 설정 | 주소 `https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService`. 인증키는 기존 `DATA_GO_KR_SERVICE_KEY`(특일 정보 활용 승인 필요)를 함께 쓴다. 없으면 dev 는 목업 |
| `TOUR_BASE_URL` | 실제 행사 연동 시 설정 | 실제 행사 연동 시 설정 | 주소 `https://apis.data.go.kr/B551011/KorService2`. TourAPI 활용 승인을 받은 기존 `DATA_GO_KR_SERVICE_KEY`와 카카오 주소·REST API 키를 함께 설정. 없으면 dev 는 목업 |
| `TOSSPLACE_BASE_URL` | 실제 토스 POS 연동 시 필수 (없으면 목업) | 넣지 않음 (기본값이 실제 주소) | 주소 `https://open-api.tossplace.com/api-public/openapi/v1`. 🚨 dev 는 compose 기본값이 목업이라 키만 넣으면 계속 목업으로 간다. 키 두 개와 함께 넣는다 |
| `TOSSPLACE_ACCESS_KEY` · `TOSSPLACE_ACCESS_SECRET` | 실제 토스 POS 연동 시 설정 (`TOSSPLACE_BASE_URL` 과 함께, 없으면 목업) | 토스 POS 연동 시 필수 (없으면 토스 POS 연결 등만 503) | 토스플레이스 Open API 앱 키 쌍 (#351, 헤더 `x-access-key` · `x-secret-key`). 웹훅 서명 secret 과 다른 값 |
| `NAVER_DATALAB_BASE_URL` · `NAVER_CLIENT_ID` · `NAVER_CLIENT_SECRET` | 실제 검색어 트렌드 연동 시 설정 | 실제 검색어 트렌드 연동 시 설정 | 주소 `https://naverapihub.apigw.ntruss.com/search-trend/v1`, NAVER API HUB Application의 Client ID·Client Secret. 기존 Developers 키와 구분. 키가 있어도 목업에는 가짜 값만 전달 |

- 값이 없는 키는 **빈 값으로 두지 말고 아예 넣지 않습니다** (빈 값도 그대로 환경변수로 들어간다)
- 🚨 prod 에는 `DB_URL` · `DB_USER` · `DB_PASSWORD` · `REDIS_HOST` 를 넣지 않습니다 (prod 스택이 넣어 준다). dev 에는 DB 값 3개만 넣고 `REDIS_HOST` 는 넣지 않습니다 (같은 EC2 의 Redis 컨테이너)
- dev 의 온프레미스 DB 방화벽은 dev EC2 고정 IP(dev 스택 출력 `Url`)만 허용합니다. dev 스택을 다시 만들면 IP 가 바뀌므로 방화벽도 고칩니다
- 🚨 `/internal/**` 는 서버끼리만 부르는 주소입니다. dev 화면 nginx(`frontend/nginx.conf`)와 prod CloudFront 는 `/api/*` 만 서버로 넘기므로 밖에서 닿지 않고, prod ALB 는 `/internal/*` 를 403 으로 한 번 더 막습니다 (`prod.yml` 의 `BlockInternalRule`). 이 경로를 nginx · CloudFront 에 추가하지 않습니다
- 새 환경변수를 만들면 이 표와 틀 파일도 함께 고칩니다

날씨의 로컬·dev 기본은 목업입니다. 실제 날씨를 사용할 때만 위 네 값을 함께 설정합니다. 틀 파일의 날씨 항목을 사용하지 않으면 네 행을 모두 제거합니다. 카카오와 기상청 중 하나만 목업이면 `WEATHER_CONFIGURATION_REQUIRED`로 거절합니다. 환경변수 변경은 `docker compose up -d --build app`으로 앱을 다시 생성해야 반영됩니다. 목업 호출에는 실제 키를 전달하지 않습니다.
