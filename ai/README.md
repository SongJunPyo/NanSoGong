# ai — AI 서비스 (Python · FastAPI)

Spring 이 부르는 **내부용 AI 서버**입니다. Spring 이 작업(`jobId`)을 넘기면 접수만 하고 바로 답하고, 워커가 LangGraph 그래프를 돌려 진행 · 결과를 Spring 에 보고합니다.
지금 붙어 있는 작업은 레시피 초안(`RECIPE_DRAFT`) · 신메뉴 추천(`NEW_MENU_SUGGEST`) · 메뉴 개선 추천(`MENU_IMPROVE_SUGGEST`) · 쿠폰 제안(`COUPON_SUGGEST`) · 발주 제안(`PURCHASE_SUGGEST`) · 매출 AI 분석(`OPERATIONS_ANALYSIS`, `scope: SALES`) · 홈 AI 운영 분석(`OPERATIONS_ANALYSIS`, `scope: HOME`)입니다. 실제 Spring · 실제 모델 · 실제 LangSmith 로 확인한 범위는 [실제 연결 확인 범위](#실제-연결-확인-범위)에 있습니다. Spring 은 레시피 초안 · 신메뉴 추천 · 메뉴 개선 추천(사장님 요청 · 매일 05:00 자동) · 쿠폰 제안 · 매출 AI 분석 · 홈 AI 운영 분석(홈 화면 진입 시 하루 한 번 자동 · 다시 분석) 작업을 시작해 Python 을 부릅니다 (`AgentJobStartService`). 홈 화면은 아직 홈 분석 시작 API 를 부르지 않습니다.
수요예측 API(`POST /forecast`)도 있습니다. 작업이 아니라 바로 계산해서 돌려주고, 예측기는 LightGBM `lgbm-v2` 입니다 (모델 파일 `ai/models/lgbm-v2/`).

## 실행 명령

같은 이미지로 세 가지를 띄운다.

```bash
python -m app.db.migrate      # 배포할 때 한 번: ai 스키마 표 만들기 · 올리기
python -m app.serve           # API 서버 (ai-api, 이미지 기본 명령). 포트 8000
python -m app.worker          # 워커 (ai-worker). 작업을 받아 처리. 종료 신호(SIGTERM · Ctrl+C)를 받으면 지금 작업을 끝내고 멈춤
```

| 환경변수 | 쓰는 곳 | 뜻 |
|---|---|---|
| `AI_SERVICE_TOKEN` | API 서버 | Spring → Python 호출 토큰 (`X-Internal-Token`). 🚨 `INTERNAL_API_TOKEN` 과 **다른 값**을 쓴다 (방향별 토큰, 한쪽이 새어도 반대 방향은 지켜진다) |
| `AI_DATABASE_URL` | API 서버 · 워커 · migrate | ai 스키마 접속 주소 (Python 전용 계정). 예: `postgresql://ai_app:<AI_DB_PASSWORD>@postgres:5432/nansogong` |
| `SPRING_BASE_URL` | 워커 | Spring 주소 (예: `http://app:8080`) |
| `INTERNAL_API_TOKEN` | 워커 | Python → Spring 호출 토큰. Spring `app.internal.token` 과 같은 환경변수 · 같은 값 |
| `EXECUTOR_BASE_URL` | 워커 (선택) | 브라우저 실행기 주소 (예: `http://10.0.1.20:10000`). 주문서 만들기 작업과 발주 제안의 쇼핑몰(`BROWSER`) 상품 확인(#580)이 쓴다. 없으면 주문서 만들기는 `FAILED`(`EXECUTOR_NOT_CONFIGURED`), 발주 제안은 그 조회가 `LOOKUP_ERROR` 라 작업이 멈춘다 |
| `ANTHROPIC_API_KEY` · `AI_MODEL` | 워커 | Claude 키 · 모델 (기본 `claude-haiku-5-5`). Spring 설정과 같은 이름 |
| `AI_PROVIDER` · `OPENAI_API_KEY` · `OPENAI_MODEL` | 워커 | (선택) 워커만 OpenAI 로 돌릴 때 `AI_PROVIDER=openai` + OpenAI 키 + GPT 모델 이름 (기본값 없음). 기본 `anthropic`. GPT 이름을 `AI_MODEL` 에 넣지 않는다 (Spring 이 Claude 모델로 읽음) |
| `LANGSMITH_TRACING` | 워커 | `true` 면 LangSmith 로 추적을 보낸다. 기본 꺼짐 |
| `LANGSMITH_API_KEY` | 워커 | 추적을 켰을 때만 필수. 워크스페이스 단위 키를 쓴다 (개인 토큰 `lsv2_pt_` 또는 워크스페이스를 지정한 서비스 키). 조직 단위 서비스 키는 쓰지 않는다: LangSmith 가 403 으로 거절하고, 작업은 그대로 성공한 채 워커 로그에 경고만 남아 추적이 조용히 빠진다 |
| `LANGSMITH_PROJECT` | 워커 | 환경별 프로젝트 (기본 `nansogong-local`. dev 는 `nansogong-dev`, prod 는 `nansogong-prod`) |

워커는 필수 환경변수가 하나라도 없으면 이름만 알려 주고 바로 끝난다. Spring 이 400 · 404 · 409 로 거절하면 다시 시도하지 않고 `SPRING_REJECTED` 로 끝내고, 401 · 5xx · 연결 오류는 나중에 다시 시도한다.

## 로그

표준 출력에 JSON 한 줄씩 쓴다 (`app/logs.py`). 워커가 작업을 처리하는 동안은 `jobId` · `traceId`(추적을 켰을 때)가 붙는다.

```json
{"time": "2026-11-28T06:21:39.346+00:00", "level": "INFO", "logger": "app.jobs.worker", "message": "작업 1: SUCCEEDED", "jobId": 1}
```

- `docker compose logs ai-worker | grep '"jobId": 7'` 처럼 작업 하나의 로그만 볼 수 있다
- 🚨 비밀값 · 개인정보를 로그에 넣지 않는다

## 추적 (LangSmith)

`app/tracing.py`. 추적을 켜면 작업 한 번 실행이 LangSmith 루트 실행 하나가 된다.

- 루트 실행 ID 를 Spring 보고 · 제안의 `langsmithTraceId` 로 보낸다 → Spring `ai_job` · `suggestion` 에서 추적으로 찾아갈 수 있다. 재시도하면 새 실행 ID 가 생기고 `ai_job` 에는 마지막 것이 남는다
- 태그: 업무 이름 (`recipe`). 메타데이터: `jobId` · `jobType` · `workflowKey` · `graphVersion` · `attempt`. `storeId` 는 Python 이 받지 않으므로 넣지 않는다 (`jobId` 로 Spring `ai_job` 에서 찾는다)
- 주문서 만들기(`purchase-execute`)는 `browse` 단계 출력의 `actions` 에 AI 가 한 행동이 순서대로 남는다 (가린 값만. 예: `3. click c7 (button "장바구니 담기") → OK`). 발주에서 찾아갈 때는 `execution.runtime_context` 의 명령 기록에 있는 `jobId` 로 LangSmith 메타데이터를 찾는다. 조작 중 오류로 끝나면 목록이 없다: 연결 · 모델 오류(`BROWSER_ERROR`), 토큰 거절 · 계약 위반(`COMMAND_ENDED` 중 일부), 실행기 주소 없음(`EXECUTOR_NOT_CONFIGURED`). 이때는 워커 로그를 본다
- 보내기 전에 `mask()` 가 입력 · 출력 · 메타데이터 · 오류 메시지의 민감정보를 지운다: 비밀번호 · 토큰 · 쿠키 · 키 · 전화번호 · 사업자번호 · 주소 · 이메일 같은 키의 값, 글 속의 전화번호 · 사업자번호 · 이메일 · API 키 모양. 실행 환경 정보 중 환경변수 · 호스트 · 도커 · git 정보도 보내지 않는다. 라이브러리 이름 · 버전, OS 종류 · 커널 버전, Python 버전은 LangChain 추적기가 붙여서 올라간다 (`extra.runtime`)
- 마스킹되지 않는 칸: 실행 이름(`name`) · 태그(`tags`) · 이벤트(`events`) · `extra` 중 `metadata` 밖의 칸. 모델 글이 흘러가는 `new_token` 이벤트는 SDK 가 내용을 빼고 보낸다
- 인증 · 결제 단계(#40)의 값은 `auth` 키(또는 `secret_` 로 시작하는 키) 아래에 둔다 → 통째로 빠진다
- 테스트(`tests/conftest.py`)와 CI 에서는 끈다. 추적 테스트는 네트워크 없이 가짜 Client 로 보낸 내용을 확인한다

| 항목 | 값 |
|---|---|
| 언어 · 프레임워크 | Python 3.12 · FastAPI (`requirements.txt`) |
| 포트 | 컨테이너 8000. 내 PC 에서는 `http://localhost:8001` (8000 은 `web` 프로필이 쓴다) |
| Spring 에서 부르는 주소 | 내 PC · dev `http://ai-api:8000` (같은 docker compose 네트워크), prod `http://nansogong-ai-api:8000` (같은 서버의 도커 네트워크) |
| 공개 여부 | 🚨 인터넷에 열지 않는다. dev EC2 · prod 서버에서도 포트를 열지 않는다. 예외: prod 워커의 지표 포트 9101 (`/metrics` 만 응답) 은 모니터링 서버만 읽게 연다 (보안 그룹 `AppFromMonitoringAiWorkerIngress`) |
| 배포 | dev: `infra/dev/update.sh` (compose), prod: 앱 서버마다 CodeDeploy (`infra/codedeploy/scripts/start.sh`). 계정 · 표 준비부터 워커까지 자동 ([docs/rules/architecture.md 배포 범위](../docs/rules/architecture.md#배포-범위)) |

워커는 Prometheus 지표를 포트 9101 로 내보낸다 (`app/metrics.py`: LLM 호출 · 오류 · 토큰 · 응답 시간, 라벨은 작업 종류 · 모델만. 토큰 `kind` 는 `input` · `output` · `cache_read` · `cache_creation` 이고, `input` 은 캐시 몫을 포함한 전체라 합계를 낼 때는 `input` · `output` 만 더한다). 프롬프트 · 응답 문장은 넣지 않는다. LangChain 을 거치지 않는 트렌드 검색(API 서버)은 세지 않는다. 그리는 곳은 [운영 현황 상황판](../infra/README.md#운영-현황-상황판)

### 올라간 추적 점검

LangSmith 에 이미 올라간 추적에 개인정보 · 비밀값이 남았는지 내려받아 검사한다 (`scripts/check_traces.py`, #475). 읽기만 하고 모델은 부르지 않는다. CI 는 돌리지 않는다.

```bash
cd ai
python -m scripts.check_traces                                    # .env 의 LANGSMITH_PROJECT, 최근 8일
python -m scripts.check_traces --project nansogong-dev --days 14
```

- 키: 환경변수 또는 저장소 `.env` 의 `LANGSMITH_API_KEY`. 그 프로젝트를 **읽을 수 있는** 키여야 한다 (읽지 못하면 403)
- 실행 주기: [ai.md 프롬프트 · 추적 · 비용](../docs/rules/ai.md#프롬프트--추적--비용)을 따른다. 기본 기간이 8일이라 주 1회면 빈 구간이 없다. 더 오래 걸렀으면 `--days` 를 그만큼 늘린다
- 검사: ① 글 속의 전화번호 · 사업자번호 · 이메일 · API 키 모양 ② 민감 키인데 `[REDACTED]` 가 아닌 값 ③ 이름에 `name` · `phone` · `tel` · `email` · `address` 같은 단어가 있는데 마스킹 목록에도 허용 목록(`ALLOWED_KEYS`)에도 없는 칸. 입력 · 출력뿐 아니라 오류 메시지 · 메타데이터 · 이벤트도 본다
- 출력은 실행 ID · 칸 위치 · 검사 종류뿐이다 (값은 찍지 않는다). 걸린 곳은 LangSmith 화면에서 그 실행을 열어 확인한다

| 끝난 모양 | 종료 코드 | 뜻 |
|---|---|---|
| `실행 N개 검사, 0건` | 0 | 아는 모양의 개인정보는 없다 |
| 걸린 줄 + `실행 N개 검사, M건` | 1 | 확인이 필요하다. ① · ②는 마스킹(`app/tracing.py`)을 고치는 이슈를 만든다. ③은 그 칸을 마스킹 목록과 허용 목록 중 어디에 넣을지 정한다 |
| `검사한 실행이 없습니다` · `읽지 못했습니다` | 2 | 🚨 통과가 아니다. 프로젝트 이름 · 기간 · 키 권한을 확인한다 |

- 못 잡는 것: 글 속에 섞인 사람 이름 · 주소 (정해진 모양이 없다), `name` 칸에 든 사람 이름. 0건은 "유출이 없다"가 아니라 "아는 모양은 없다"는 뜻이다

### 품질 평가 (LangSmith Experiments)

실제 모델 답의 품질을 같은 입력 묶음(데이터셋)으로 재서 바꾸기 전후를 비교한다 (`evals/`, #472). 지금은 매출 AI 분석 · 홈 AI 운영 분석 · 메뉴 개선 추천 · 쿠폰 제안 · 레시피 초안 · 신메뉴 추천이 있다. 공통 방식 · 채점은 `evals/common.py`. **실제 모델을 부른다 (과금).** CI 는 돌리지 않는다.

```bash
cd ai
python -m evals.sales_analysis                    # 매출 분석. 입력마다 3번
python -m evals.home_analysis --repetitions 1     # 홈 분석. 입력마다 1번
python -m evals.menu_improve                      # 메뉴 개선 추천. 입력이 코드에 있다
SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.coupon   # 쿠폰 제안. 로컬 compose 필요 (아래)
SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.recipe   # 레시피 초안. 로컬 compose 필요
SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.new_menu # 신메뉴 추천. 로컬 compose 필요
```

- 필요한 것: 모델 키 · `AI_MODEL`, `LANGSMITH_API_KEY` (환경변수 또는 저장소 `.env`). Spring 은 가짜다 (데이터셋의 맥락을 그대로 돌려준다)
- 입력은 업무마다 계약 예시와 `evals/data/<업무>/*.json` (로컬 데모 데이터로 돌린 실제 작업의 맥락. 파일 하나 = `{ "name", "context" }`). 매출 분석의 단계(통합 · 원인 진단 · 운영 제안)는 맥락의 `workflow`, 홈 분석의 기준 날짜는 맥락의 `businessDate` 를 따른다
- 🚨 `evals/data/` 는 저장소에 올리지 않는다 (`.gitignore`). 평가하는 사람이 따로 가진다
- 데이터셋 `nansogong-<업무>-v<DATASET_VERSION>` 이 LangSmith 에 없으면 입력으로 만든다. 있으면 입력이 같은지 대조한다. 멈출 때(종료 코드 2)는 안내를 따른다

  | 안내 | 할 일 |
  |---|---|
  | 입력 파일이 없습니다 · 일부 없습니다 | 빠진 입력 파일을 받아 넣는다. `DATASET_VERSION` 은 올리지 않는다 (올리면 입력이 빠진 데이터셋이 생긴다) |
  | 입력이 지금 입력 파일과 다릅니다 | 입력 파일이나 계약 예시(`contracts/<업무>/context.response.json`)가 바뀐 것이다. 그 업무 파일의 `DATASET_VERSION` 을 올린다. 데이터셋이 바뀌면 이전 실험과는 비교할 수 없다 |
  | 개인정보 · 비밀값으로 보이는 곳이 있어 올리지 않습니다 | 데이터셋 예시는 마스킹을 거치지 않고 올라가서, 올리기 전에 추적 점검과 같은 검사를 한다. 걸린 입력 파일을 고친다 |

- `tests/test_evals_<업무>.py` 도 같은 개인정보 검사를 한다 (그 PC 에 있는 파일만. CI 는 계약 예시만 본다)
- 메뉴 개선 추천(`evals/menu_improve.py`)은 입력이 코드에 있다 (계약 예시 + 숫자 · 이름만 바꾼 가상 상황 7개, `evals/data/` 필요 없음). 지표에 `numbers_grounded` 를 더한다: 개선 방향 글의 숫자가 모두 모델이 받은 프롬프트에 있는 숫자인지 (새로 계산한 비율 · 판매가 같은 숫자를 잡는다). 걸린 숫자는 실행 출력의 `ungroundedNumbers` 에 남는다. 이 검사는 평가에만 있다 (그래프는 이름 겹침만 본다)
- 쿠폰 제안 · 레시피 초안 · 신메뉴 추천은 검사를 Spring 이 해서(쿠폰 조건 · 레시피 단위 환산 · 원가) 가짜 Spring 을 쓰지 않는다 (공통 틀 `evals/live.py`). 로컬 compose 의 실제 Spring 으로 작업을 실제로 돌리고, 결과(통과 여부 · 결과 제안의 `generation_context.revisions`)로 채점한다. 띄우는 방법 · 계정 · 로컬 DB 확인은 [연동 스모크](#연동-스모크-실제-연결-과금)와 같다. 입력은 파일이 아니라 코드에 있어 `evals/data/` 가 필요 없다
  - 쿠폰 제안(`evals/coupon.py`): 입력 = 재생성 요청 문장. 실행마다 처음 추천 → 재생성을 돌린다 (처음 추천 점수는 `initial_*`). 사전 점검 보류는 점수에서 뺀다
  - 레시피 초안(`evals/recipe.py`): 입력 = `demo-campus` 데모 메뉴 이름. 검증 실패(`VALIDATION_FAILED`)로 끝나면 한도까지 고친 것으로 센다
  - 신메뉴 추천(`evals/new_menu.py`): 입력 = 화면 시작 요청(조건 없음 · 사장님 조건 · 남은 재료 먼저 · 요즘 뜨는 메뉴), 재료는 `demo-campus` 데모 재료 이름. 매장 자료 부족은 점수에서 뺀다
  - 끝나면 통과하지 못한 결과의 모양(오류 코드 · 제안 상태)과, 워커 추적의 검증 단계에서 모은 **검증 실패 사유 코드 수**(다시 쓰기 원인)를 출력한다
- 결과는 LangSmith → Datasets & Experiments 에서 실험끼리 비교한다. 실험 메타데이터에 모델 이름 · `graphVersion` 이 남는다

| 지표 | 뜻 | 좋은 방향 |
|---|---|---|
| `first_pass` | 다시 쓰기 없이 출력 검사를 통과해 저장까지 간 비율 | 높을수록 |
| `revisions` | 다시 쓰기 횟수 평균 (0 ~ `MAX_REVISIONS`). 출력 검사까지 간 실행만 센다 | 낮을수록 |
| `success` | 한도 안에 통과해 저장까지 간 비율 | 높을수록 |
| `numbers_grounded` | 글의 숫자가 모두 프롬프트에 있는 숫자인 비율 (메뉴 개선 추천) | 높을수록 |

- 토큰 · 시간 · 비용은 LangSmith 가 실행마다 기록한다. 다시 쓰기에서 받은 문제 목록은 실행 출력의 `problems` 에 남는다
- 한 번에 하나만 바꿔 비교한다 (프롬프트를 바꿀 땐 모델 고정, 모델을 바꿀 땐 프롬프트 고정)

## 실행

```bash
docker compose --profile ai up -d --build                       # 서버 · DB 등 + AI API 서버만
docker compose --profile ai --profile ai-worker up -d --build   # + 저장소 준비 · 표 만들기 · 워커
```

- 처음 한 번: `.env` 에 `AI_SERVICE_TOKEN` · `AI_DB_PASSWORD` · `AI_DATABASE_URL` · `INTERNAL_API_TOKEN` 을 넣는다 (`.env.example` 의 AI 칸). 워커가 실제로 작업을 처리하려면 `ANTHROPIC_API_KEY` 도 필요하다 (과금)
- 🚨 `AI_SERVICE_TOKEN` 과 `INTERNAL_API_TOKEN` 은 서로 다른 값으로 만든다
- 🚨 내 PC 의 `AI_DATABASE_URL` 은 내 PC postgres(`@postgres:5432`)만 가리킨다. 팀 공용 DB 의 `ai` 스키마는 dev 워커가 쓰는 곳이라, 거기를 가리키면 내 PC 워커가 dev 작업을 가져가 내 PC Spring 으로 보낸다
- `ai-worker` 프로필은 `ai-db-init`(계정 · 스키마, `infra/ai-db/init.sql`) → `ai-migrate`(표) → `ai-worker` 순서로 뜬다. 앞 단계가 실패하면 뒤 단계는 뜨지 않는다 (`docker compose logs ai-db-init` 로 이유 확인)
- VS Code 로 Spring 을 띄울 때: `.env` 에 `SPRING_BASE_URL=http://host.docker.internal:8080` 을 넣고 서비스 이름을 적어서 띄운다. 이름을 적지 않으면 app 컨테이너가 같이 떠서 VS Code 서버와 8080 이 부딪힌다

  ```bash
  docker compose --profile ai --profile ai-worker up -d --build ai-api ai-worker
  ```

- 워커는 Spring 이 뜰 때까지 기다리지 않는다. Spring 이 꺼져 있는 동안 처리하던 작업은 재시도하며 시도 횟수를 쓴다 (3번 실패하면 `RETRY_EXHAUSTED`)
- dev EC2 는 `ai` 프로필(API 서버)을 켜고, 비밀 `nansogong/dev` 에 `AI_DB_PASSWORD` 가 있으면 `ai-worker` 프로필도 켠다 (`infra/dev/update.sh`). 워커가 실패해도 서버 · 화면은 그대로 돈다
- prod 는 앱 서버마다 워커가 하나씩 뜬다 (ASG 2~4대). 같은 작업 저장소를 나눠 쓰고, 한 작업은 선점한 워커 하나만 처리한다
- http://localhost:8001/health → `{"status":"UP"}`
- 작업 API 를 쓰려면 `AI_SERVICE_TOKEN` · `AI_DATABASE_URL` 이 있어야 한다 (없으면 401 · 503)
- http://localhost:8001/docs → API 문서 (FastAPI 자동 생성)
- Spring 컨테이너에서 확인: `docker compose exec app wget -qO- http://ai-api:8000/health`

### 브라우저 실행기 (`executor/`, #462)

AI 서비스와 다른 이미지(`Dockerfile.executor`, Playwright 공식 이미지 + Chromium)로 띄운다. 모델 SDK · DB 라이브러리 · 공용 비밀값은 넣지 않는다.

```bash
docker compose --profile executor up -d --build executor          # http://localhost:10000/health
```

- 환경변수 (`executor/serve.py`): `SPRING_BASE_URL`(필수) · `SAEBYEOK_MALL_BASE_URL` · `HANBAGUNI_MALL_BASE_URL`(하나 이상) · `EXECUTOR_PORT`(기본 10000) · `EXECUTOR_WORK_DIR`(기본 임시 폴더). 없으면 이름만 알려 주고 멈춘다
- 🚨 쇼핑몰 주소는 **실행기 Chromium 이 여는 주소**다. 컨테이너 안의 `localhost` 는 컨테이너 자신이라, compose 는 `host.docker.internal:3100 · 3200` 을 넣는다 (app 의 `*_SERVER_BASE_URL` 과 같은 값). 쇼핑몰은 내 PC 에서 `npm run dev`
- 🚨 지금은 **컨테이너 실행기로 내 PC 쇼핑몰 개발 서버에 로그인할 수 없다** (확인함). 쇼핑몰 개발 서버(Next 16)가 `localhost` 가 아닌 주소에서 온 화면 리소스(`/_next/…`) 요청을 막아 로그인 화면 스크립트가 돌지 않고, 명령이 `FAILED` · `LOOKUP_ERROR` 로 끝난다. 쇼핑몰 설정에 `allowedDevOrigins: ['host.docker.internal']` 이 들어가면 풀린다 (#516 에 요청함). 그 전까지는 실행기를 내 PC 에서 띄우고(아래) 쇼핑몰 주소를 `http://localhost:3100` 으로 쓴다. 배포된 쇼핑몰(Vercel)을 여는 dev EC2 실행기는 해당하지 않는다
- AI 워커가 실행기를 부르게 하려면 `.env` 에 `EXECUTOR_BASE_URL=http://executor:10000` 을 넣는다
- 결과(상품 · 검색 · 주문서 · 주문 내역)는 `executor/reading.py` 가 쇼핑몰 화면의 `data-*` 속성을 고정 코드로 읽는다 ([demo-mall 실행기가 읽는 값](../demo-mall/README.md#실행기가-읽는-값)). 🚨 compose 실행기가 만든 주문서 링크는 출처(`host.docker.internal`)가 Spring 의 쇼핑몰 주소(`localhost`)와 달라 Spring 이 거절한다. 주문서 만들기까지 확인하려면 실행기를 내 PC 에서 띄운다
- 🚨 `requirements-executor.txt` 의 `playwright` 는 정확한 버전으로 고정한다. 이미지 태그(`playwright/python:v…`)의 내장 브라우저가 그 버전용이라, 올릴 때 둘을 같이 바꾼다
- 내 PC 에서 이미지 없이 띄우기: `pip install -r requirements-executor.txt` → `playwright install chromium` → 환경변수를 넣고 `python -m executor.serve`
- AWS 는 compose 가 아니라 실행기 전용 EC2 에 둔다. 이미지 빌드 · 배포 · 환경변수 전달은 #467
- 🚨 compose 밖에서 띄울 때는 compose 에만 적힌 설정을 `docker run` 옵션으로 옮긴다: `--init` (Chromium 하위 프로세스 정리) · `--shm-size=1g` (Chromium 공유 메모리) · `--stop-timeout 40` (끌 때 처리 중인 명령 · 결과 보고를 30초 기다린다)

## 테스트

```bash
cd ai
python -m venv .venv && . .venv/bin/activate     # Windows: .venv\Scripts\activate
pip install -r requirements-dev.txt
pytest
```

- 작업 등록부 · 체크포인트 테스트는 testcontainers 로 Postgres 17 컨테이너를 띄운다 → **Docker Desktop 이 켜져 있어야 한다.** Docker 가 없으면 내 PC 에서는 그 테스트만 건너뛰고, CI(`CI=true`)에서는 실패한다
- 실제 모델 · 실제 Spring · 실제 LangSmith · 실제 쇼핑몰을 부르지 않는다 (`tests/fakes.py`, `tests/test_tracing.py`, 가짜 실행기 `tests/fake_executor.py`)
- 수동 확인 (실제 모델, 과금): `python -m tests.manual.try_browser_loop` — 실제 모델이 메모리 속 데모 쇼핑몰(`tests/fake_browser.py`)을 조작하는 과정을 한 단계씩 출력한다 (브라우저 조작 루프, #461). 행동 하나에 모델 호출 한 번이고, `.env` 의 `AI_PROVIDER` · `AI_MODEL` · 키를 읽는다. `--scenario lookup` · `--goal "…"` · `--show-pages` 는 파일 머리말에 있다. 호출마다 토큰 수(입력 · 그중 캐시 읽기 · 캐시 쓰기 · 출력)와 합계를 출력하고, `--no-cache` 로 프롬프트 캐싱을 끄고 돌려 캐싱 전후 입력 토큰을 비교한다. `pytest` 에서는 돌지 않는다

### 연동 스모크 (실제 연결, 과금)

로컬 compose 의 실제 Spring · 실제 모델 · 실제 LangSmith 로 업무마다 작업 1건을 끝까지 돌리고 결과 표를 낸다 (`scripts/smoke.py`, #473). 배포 전과 큰 변경(프롬프트 · Spring 내부 API · 그래프) 뒤에 돌린다. **실제 모델을 부른다 (과금).** CI 는 판정 함수 테스트(`tests/test_smoke.py`)만 돌린다.

```bash
# 저장소 루트. 🚨 DB_URL 을 비워 Spring 이 로컬 postgres 컨테이너에 붙게 한다 (.env 의 DB_URL 은 팀 공용 DB)
DB_URL= docker compose --profile ai --profile ai-worker up -d --build
bash infra/demo-data/load.sh local

cd ai
SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m scripts.smoke
python -m scripts.smoke --only coupon --only rejected    # 업무 고르기 (여러 번 줄 수 있다)
python -m scripts.smoke --out ../smoke-result.md         # 결과 표를 파일로도 저장
```

- 업무: `recipe` · `new_menu` · `menu_improve` · `coupon` · `sales` · `home`(다시 분석 `refresh=true`) · `rejected`(실패 경로)
- 업무마다 확인: 작업이 `SUCCEEDED` 로 끝남 → 결과 조회 → 로컬 DB `ai_job` · `suggestion` 의 `langsmith_trace_id` 가 같음 → LangSmith 에 그 루트 실행이 있음 → 그 추적의 개인정보 점검([올라간 추적 점검](#올라간-추적-점검)과 같은 검사) 0건
- 실패 경로: Spring 에 없는 작업 번호로 Python 에 쿠폰 작업을 직접 넣어, 맥락 조회 404 → `SPRING_REJECTED` 로 끝나는지 본다
- Spring 컨테이너의 `DB_URL` 이 로컬 postgres 가 아니면 시작하지 않는다. DB 는 로컬 postgres 컨테이너 안의 `psql` 로 읽기만 한다
- 필요한 것: `.env` 의 `LANGSMITH_TRACING=true` · `LANGSMITH_API_KEY`(읽기 권한) · `AI_SERVICE_TOKEN`, 데모 계정 로그인(환경변수 `SMOKE_LOGIN_ID` · `SMOKE_PASSWORD`. 코드 · 커밋에 넣지 않는다). 모델은 워커와 같이 `.env` 의 `AI_PROVIDER` · `AI_MODEL` 을 따른다
- `.env` 가 없는 폴더(git worktree 등)에서 돌릴 때: compose 와 스크립트에 모두 `--env-file <원래 폴더>/.env` 를 주고, 같은 로컬 DB 를 쓰려면 `COMPOSE_PROJECT_NAME=nansogong` 도 준다
- 계정은 `demo-campus` 를 쓴다. 스모크는 그 매장에 AI 작업 · 제안을 남기므로 시연용 계정(`demo-home`)은 쓰지 않는다
- 종료 코드: 0 = 모두 통과, 1 = 통과하지 못한 업무가 있음 (건너뜀 포함), 2 = 시작하지 못함
- 출력은 작업 번호 · 상태 · 판정 · 추적 ID 뿐이다. 토큰 · 비용은 LangSmith 에서 본다

### 실제 연결 확인 범위

pytest(가짜 Spring · 가짜 모델)와 별개로, 실제 연결로 돌려 본 범위다. 실제 Spring 은 로컬 compose + 데모 데이터다. 새로 확인하면 이 표를 고친다.

| 업무 | 실제 Spring | 실제 모델 | 실제 추적 | 확인한 것 | 남은 빈 곳 |
|---|---|---|---|---|---|
| 레시피 초안 | ✅ | ✅ | ✅ | 스모크 정상 1건. 실제 Spring + 가짜 모델로 정상 · 검증 실패 · 401 뒤 재시도 | - |
| 신메뉴 추천 | ✅ | ✅ | ✅ | 스모크 정상 1건 (조건 없음). 실제 OpenAI(`gpt-5-nano`)로 정상 2건 (조건 없음 · 있음. 그때 입력 칸 이름은 `focus` 가 아니라 `condition`). 재고 근거 `evidence.stock` 저장 | - |
| 메뉴 개선 추천 | ✅ | ✅ | ✅ | 스모크 정상 1건 | - |
| 쿠폰 제안 | ✅ | ✅ | ✅ | 스모크 정상 1건. 실제 Spring + 가짜 모델로 검토 대기 · 사전 점검 보류 · 검증 보류 저장, 저장한 제안 승인 | - |
| 매출 AI 분석 | ✅ | ✅ | ✅ | 스모크 정상 1건 (한 주 + 비교 기간). 정상 3건 (한 주 · 한 달 + 비교 기간, 비교 기간 없음). 증감 방향 검사는 가짜 Spring(만든 한 주 치 자료 6가지) + 실제 모델 18회로 맞는 문장을 잘못 건 것 0건 | 증감 방향을 틀리게 쓴 문장을 잡는 것은 테스트로만 확인 (모델이 틀린 문장을 쓴 적이 없음) |
| 홈 AI 운영 분석 | ✅ | ✅ | ✅ | 스모크 다시 분석(`refresh=true`) 1건, 같은 날 다시 부르면 새로 시작하지 않음. 오늘 판매 자료를 아직 받지 못한 날 1건. 가짜 Spring + 실제 모델로 4가지 상황 (계약 예시 · 읽지 못한 자료 · 처리할 일이 없는 날 · 겹치는 쿠폰 제안) | 홈 분석 고유의 실패 경로 (맥락 거절 등) |
| 발주 제안 | ❌ | ❌ | ❌ | 지금 그래프(품목 단위 `purchase_item.py`, #452)는 가짜 Spring · 가짜 모델 테스트만. 이전 거래처 단위 그래프로는 실제 Spring · 목업 거래처 · 목업 쇼핑몰 · 실제 모델로 연동 거래처 2건 · 쇼핑몰 거래처 1건을 돌렸고, 추적에서 판매자 이름 `sellerName` 이 `[REDACTED]` 로 지워진 것을 확인 | 지금 그래프 전체 (스모크에 추가 예정, #473) |
| 실패 경로 (공통) | ✅ | - | - | 스모크: Spring 에 없는 작업 → 맥락 404 → `SPRING_REJECTED`, 다시 시도하지 않음 | Spring · 워커가 멈췄을 때 (#476) |

- 추적은 업무마다 같은 것을 본다: 작업마다 루트 실행 하나 · 태그 · 메타데이터, `ai_job` · `suggestion` 의 `langsmith_trace_id` 와 같은 실행 ID, 올라간 내용에 토큰 · 키 · 전화번호 · 사업자번호 · 이메일 없음
- 주문서 만들기(`PURCHASE_EXECUTE`)는 목표 글에 판매자 이름을 넣지 않는다(#564). 모델이 보는 쇼핑몰 화면 글에는 쇼핑몰이 공개한 판매자 표시 이름이 남는다
- 모델: 스모크는 `claude-sonnet-5-5`, 그 밖의 실제 모델 확인은 따로 적지 않았으면 `claude-haiku-5-5`

## 작업 API (Spring → Python)

모두 `X-Internal-Token` 이 필요하다. 모양은 `app/models/job.py`, 결정 배경은 #34 ⑥.

| 경로 | 하는 일 |
|---|---|
| `POST /jobs` `{ jobId, jobType, workflowKey, input }` | 접수. 새 작업 202, 같은 `jobId` · 같은 내용 200(기존 작업), 내용이 다르면 409 `JOB_CONFLICT`. 그래프가 없는 종류는 400 `UNSUPPORTED_JOB_TYPE`, 입력이 종류에 안 맞으면 400 `INVALID_JOB_INPUT` |
| `GET /jobs/{jobId}` | 조회 (Spring 이 대조 · 복구할 때). 화면은 이 API 가 아니라 Spring `ai_job` 을 본다 |
| `POST /jobs/{jobId}/cancel` | 취소. 처리 중이면 워커가 다음 단계 전에 멈춘다. 끝난 작업은 그대로 |

진행 · 결과는 Python 이 Spring `POST /internal/ai-jobs/{jobId}/reports` 로 `seq` 순서대로 보낸다 (보고 편지함 `ai.job_report`).

| `jobType` | `input` | 실패 코드 (`errorCode`) |
|---|---|---|
| `RECIPE_DRAFT` | `{ "menuName": "딸기라떼" }` (필수, 100자). 옵션 메뉴면 `baseMenuName` 도 준다 ([계약](../contracts/recipe-draft/README.md#옵션-메뉴-초안-220)) | `VALIDATION_FAILED` · `GENERATION_FAILED`. 옵션인데 맥락에 기본 메뉴가 없으면 `BASE_MENU_NOT_FOUND` |
| `NEW_MENU_SUGGEST` | `{ "focus": "겨울 따뜻한 음료" }` (선택, 100자). #133 에 정한 이름이다 ([계약](../contracts/new-menu/README.md)). 모르는 칸은 버려진다 | 위 둘 + `INSUFFICIENT_DATA` (매장 품목 부족, 기준은 아래 링크) · `FOCUS_OFF_TOPIC` (조건이 카페 메뉴와 관계없음) · `FOCUS_UNKNOWN_ITEM` (조건의 재료를 알 수 없음) · `SELECTED_ITEM_UNAVAILABLE` (고른 재료가 사용 중 품목에 없음) · `SELECTED_ITEMS_MISMATCH` (고른 재료로 한 메뉴를 만들 수 없음) |
| `MENU_IMPROVE_SUGGEST` | `{ "menuId": 10 }` (필수, 대상 기본 메뉴. [계약](../contracts/menu-improve/README.md)) | `GENERATION_FAILED`. 맥락 409(원가를 계산할 수 없게 됨)는 `SPRING_REJECTED` ([AI 규칙 메뉴 개선 추천](../docs/rules/ai.md#메뉴-개선-추천)) |
| `PURCHASE_SUGGEST` | `{}` (품목 발주 제안. 품목 · 거래처는 맥락으로 받는다). "대안 추천 받기"면 `{ "suggestionId": 140, "baseVersion": 1 }` (둘 다 필수, 한 칸만 오면 400. [계약](../contracts/purchase-suggest/README.md#대안-추천-받기)) | `VALIDATION_FAILED` · `GENERATION_FAILED` (넣을 후보 없음) · `MALL_AUTH_REQUIRED` (조회 중 쇼핑몰 로그인 필요) · `LOOKUP_FAILED` (조회 오류). 주고받는 모양은 [발주 제안 계약](../contracts/purchase-suggest/README.md) |
| `PURCHASE_EXECUTE` | `{ "commandId": "…" }` (실행기에 보낸 `CREATE_CHECKOUT` 명령 번호. 명령 본문 · 토큰은 토큰 API 로 받는다. [계약](../contracts/purchase-execute/README.md)) | 주문서에 도착하면 `SUCCEEDED`. 그 밖 `STEP_LIMIT` · `PAGE_ERROR` · `COMMAND_ENDED`(실행기가 먼저 끝냄 · 토큰 거절) · `BROWSER_ERROR`(조작 중 연결 · 모델 오류, 다시 시도하지 않음) · `GENERATION_FAILED`(모델이 연달아 형식 오류) · `EXECUTOR_NOT_CONFIGURED`. 업무 결과는 실행기 보고가 기준이다 |
| `COUPON_SUGGEST` | `{}` (칸 없음. 재생성 입력은 구현-2-7) | `GENERATION_FAILED`. 사전 점검 · 검증 실패는 실패가 아니라 `NEEDS_FIX` 제안을 저장하고 `SUCCEEDED` ([계약](../contracts/coupon-suggest/README.md)) |
| `OPERATIONS_ANALYSIS` | `scope` 로 입력 모양이 정해진다. 매출 분석 `{ "scope": "SALES", "from": "2026-11-01", "to": "2026-11-30", "compareFrom": null, "compareTo": null }` ([계약](../contracts/sales-analysis/README.md)), 홈 분석 `{ "scope": "HOME", "businessDate": "2026-12-02" }` ([계약](../contracts/home-analysis/README.md)) | `GENERATION_FAILED` · `VALIDATION_FAILED` (다시 써도 출력 검사에 걸림). 제안이 아니라 분석 결과를 저장하고 `SUCCEEDED` ([AI 규칙 매출 AI 분석](../docs/rules/ai.md#매출-ai-분석) · [홈 AI 운영 분석](../docs/rules/ai.md#홈-ai-운영-분석)) |

모든 작업 공통 실패 코드: `SPRING_REJECTED` · `RETRY_EXHAUSTED`. 신메뉴 추천 규칙은 [AI 규칙 신메뉴 추천](../docs/rules/ai.md#신메뉴-추천).

## 수요예측 API (Spring → Python)

`POST /forecast` (`X-Internal-Token` 필요). Spring 예측 스케줄러가 매장 단위로 부르면 바로 계산해서 돌려준다. 요청 · 응답 모양과 오류 코드는 [contracts/forecast](../contracts/forecast/README.md), 코드는 `app/forecast/`.
예측기는 서버가 뜰 때 한 번 불러온다. 불러오지 못하면 서버는 그대로 뜨고 `/forecast` 만 503 `FORECAST_NOT_READY` 다.

## 트렌드 키워드 API (Spring → Python)

`POST /trend-keywords` (`X-Internal-Token` 필요). Claude 웹 검색으로 최근 2주 카페 메뉴 · 재료 키워드 1 ~ 4개와 근거 글을 찾아 바로 돌려준다 (`app/trends/`). 몇 분 걸릴 수 있다. 모양 · 오류 코드는 [contracts/trend-keywords](../contracts/trend-keywords/README.md), 규칙은 [docs/rules/ai.md 트렌드 키워드](../docs/rules/ai.md#트렌드-키워드).
`ANTHROPIC_API_KEY` 가 없으면 서버는 그대로 뜨고 `/trend-keywords` 만 503 `TREND_NOT_READY` 다.

## AI 작업 저장소 (Postgres `ai` 스키마)

- 표: 작업 등록부(`ai.job`) · 보고 편지함(`ai.job_report`) · LangGraph 체크포인트. 규칙은 [DB 규칙 AI 작업 저장소](../docs/rules/db.md#ai-작업-저장소-ai-스키마)
- 순서: ① `ai` 스키마 · Python 전용 계정(`ai_app`) 만들기 → ② 표 만들기 · 올리기
  1. `bash infra/ai-db/init.sh local` (저장소 최상위에서). `.env` 의 `AI_DB_PASSWORD` 가 필요하다 (`openssl rand -hex 24`). 여러 번 실행해도 된다
  2. 배포 명령 `python -m app.db.migrate` (`AI_DATABASE_URL` 의 DB). 서버 · 워커는 실행 중에 표를 만들지 않는다
- 새 표 · 칸은 `app/db/migrations/` 에 다음 번호 SQL 파일로 추가한다. 이미 적용된 파일은 고치지 않는다
- `ai_app` 은 `ai` 스키마만 쓸 수 있고 업무 표(public) 권한이 없다. dev · prod 는 배포 때 자동으로 준비한다 ([docs/rules/db.md AI 작업 저장소](../docs/rules/db.md#ai-작업-저장소-ai-스키마))

## 규칙

- 업무 표를 직접 읽거나 바꾸지 않는다. 데이터는 Spring 내부 API 로만 ([AI 규칙](../docs/rules/ai.md))
- 테스트에서 실제 모델을 부르지 않는다 (과금). 가짜 모델을 쓴다
- 라이브러리를 추가하면 `requirements.txt` 를 고치고 `--build` 로 다시 만든다
- 내부 API 는 `X-Internal-Token` 헤더(환경변수 `AI_SERVICE_TOKEN`)를 검사한다 (`app/security.py`). 토큰을 설정하지 않은 서버는 내부 API 를 모두 401 로 거절한다. `/health` · `/metrics` 는 검사하지 않는다
- 오류 응답은 Spring `BusinessException` 과 같은 `{ "code", "message" }` 모양이다 (`app/errors.py`). 요청 값 검증 실패는 422 가 아니라 400 `INVALID_REQUEST`
- Windows 에서 `pip install -r` 이 `cp949` 오류로 멈추면 `PYTHONUTF8=1` 을 켜고 다시 실행한다 (requirements 파일의 이모지 주석 때문)
