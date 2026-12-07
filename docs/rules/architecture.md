# 아키텍처

**Spring Boot가 업무 · 승인을 관리하고, Python · LangGraph가 AI 작업을 수행하는 구조**입니다. 사용자에게는 하나의 매장 운영 에이전트로 보입니다.

- 이 문서는 **목표 구조**입니다. Python 서비스는 작업 접수 · 워커 · 레시피 초안 흐름부터 만들고 있습니다. 실행기는 코드 · 이미지(`ai/executor/` · `ai/Dockerfile.executor`)와 실행기 전용 EC2 배치(#467)가 있고, 실제 Spring · 데모 쇼핑몰로 확인하는 것이 남았습니다 (#462). 실행기와 주고받는 명령 · 결과는 [실행기 계약](../../contracts/executor/README.md)이 정합니다.
- 온라인 쇼핑몰 발주의 주문 상대는 우리가 만들어 배포한 **데모 쇼핑몰**입니다 (#457). 실제 쇼핑몰(쿠팡 등) 주문은 하지 않습니다 ([미정 사항](#미정-사항)).
- 실행 방법 · 환경 구성(local / dev / prod) · CI/CD는 [README](../../README.md)에 있습니다.

## 시스템별 역할

| 구성 | 역할 |
|---|---|
| React PWA | 매장 운영 화면, AI 요청, 제안 검토 · 승인, 진행 · 결과 확인 |
| Spring Boot | 사용자 · 매장 권한, 업무 데이터, 발주량 · 원가 계산, 제안 · 승인 · 주문 · 입고 기록 |
| Python / FastAPI | AI 작업 접수 · 조회 · 재개 API, 수요 예측 API |
| Python / LangGraph | 업무별 AI 흐름, 모델 · 도구 호출, 검증 후 수정, 영속 상태 저장 · 중단 · 재개 |
| 브라우저 실행기 | 쇼핑몰 화면용 브라우저를 띄워 AI 워커에 브라우저 도구를 준다. Spring 의 명령(상품 조회 · 검색 · 주문서 만들기 · 주문 내역 확인)을 처리하고 결과를 보고한다. 결제하지 않는다 |
| 데모 쇼핑몰 | 온라인 쇼핑몰 발주의 주문 상대 (계정 · 검색 · 장바구니 · 주문서 · 주문 내역). 실제 돈은 나가지 않는다 |
| PostgreSQL | 업무 기록과 AI 작업 · 체크포인트 저장. 스키마 · 권한을 나눈다 |
| Redis | 기존 인증 · 캐시, 쇼핑몰 연결 토큰(암호화) 등 |
| LangSmith | 민감정보를 뺀 AI 호출 · 도구 사용 · 오류 · 사용량 추적 |

브라우저 실행기는 **우리 서버의 전용 EC2 1대**(dev · prod 각각)에서 Playwright 로 돈다 (#457). 외부 페이지를 여는 프로그램이라 DB · Redis 에 닿지 않는 별도 보안 그룹에 둔다 ([배포 범위](#배포-범위)).

- 쇼핑몰 화면 조작(검색 · 상품 확인 · 옵션 · 수량 · 장바구니 · [주문하기])은 AI 워커가 브라우저 도구로 한다 ([AI 규칙 도구 권한 · 승인](ai.md#도구-권한--승인)).
- 주문서와 승인 범위의 대조는 실행기의 고정 코드가 한다. AI 가 말한 값을 그대로 믿지 않는다.
- 결제는 실행기 · AI 가 하지 않는다. 사장님이 주문서 링크를 열어 쇼핑몰 화면에서 직접 한다.

## 전체 요청 흐름

```mermaid
flowchart TD
    U[사장님 PWA] --> S[Spring Boot<br/>권한 · 업무 데이터 · 계산 · 승인]
    S <--> A[Python FastAPI<br/>작업 접수 · 조회 · 재개 · 예측]
    A --> G[LangGraph 워커<br/>AI 흐름 · 영속 상태]
    G --> C[Claude API]
    G <-->|데이터 · 계산 · 검증 · 결과| S
    S <-->|명령 · 결과| D[브라우저 실행기<br/>전용 EC2 · 별도 보안 그룹]
    G -->|브라우저 도구 · 명령 전용 토큰| D
    D --> M[데모 쇼핑몰]
    U -.->|주문서 링크로 결제| M
    S --> DB[(업무 DB)]
    G --> CP[(작업 등록부 · 체크포인트)]
```

- Spring 이 실행기에 명령을 보낸다. 실행기는 받았음만 바로 답하고, 끝나면 결과를 Spring 에 보낸다. 명령 · 결과의 모양은 [실행기 계약](../../contracts/executor/README.md)을 따른다.
- Spring 은 명령을 보낼 때 그 명령 하나에만 쓰는 토큰을 발급한다. AI 워커는 그 토큰으로 실행기의 브라우저 도구를 바로 부른다 (클릭마다 Spring 을 거치지 않는다). 브라우저 도구의 모양은 [브라우저 도구 계약](../../contracts/browser-tools/README.md)을 따른다.
- 실행기에는 Claude API 키를 두지 않는다. 모델은 AI 워커만 부른다.
- 실행기는 포트 10000(`EXECUTOR_PORT`)에서 명령과 브라우저 도구 요청을 받고, 결과 보고 · 연결 토큰 받기는 `SPRING_BASE_URL` 의 `/executor/**` 로 한다. AI 워커는 `EXECUTOR_BASE_URL` 로 실행기를 부른다 ([AI README 브라우저 실행기](../../ai/README.md#브라우저-실행기-executor-462)). Spring 도 같은 이름의 값(`app.purchase.executor-base-url`)으로 실행기에 명령을 보낸다 (비었을 때는 [주문서 만들기](domain.md#온라인-쇼핑몰-주문-대기--주문서), #408).

1. **일반 업무:** PWA → Spring → 도메인 service → DB. Python 장애나 실행기 오프라인이 기본 조회 · 수동 업무를 막지 않는다.
2. **AI 요청:** PWA → Spring 권한 확인 → Python 작업 API (영속 수락) → 워커가 LangGraph 실행.
3. **계산 · 검증:** LangGraph 도구 → Spring 내부 API → 도메인 service. Python은 업무 표를 직접 바꾸지 않는다.
4. **제안:** 그래프 결과 → Spring 검증 · 버전 저장 → 승인 카드.
5. **외부 실행:** 건별 승인 → Spring 승인 · 실행 기록 → 실행 → 결과 보고 → Spring 기록. 쿠폰 POS 등록 · 연동 거래처(`API`) 발주는 Spring 이 바로 보낸다.
6. **온라인 쇼핑몰 발주:** 품목별 승인 → 쇼핑몰별 주문 대기 → 사장님 [주문서 만들기] → Spring 실행 기록 · 명령 `CREATE_CHECKOUT` → AI 워커가 브라우저 도구로 장바구니 · [주문하기] → 실행기가 주문서를 승인 범위와 대조해 링크 보고 → 사장님이 링크로 쇼핑몰 화면에서 결제 → Spring 이 `LIST_ORDERS` 로 결제를 확인해 기록 ([도메인 규칙 발주 실행](domain.md#발주-실행)).

## Spring과 Python의 경계

Spring은 **업무적으로 맞는지**를, LangGraph는 **어떤 단계를 수행할지**를 맡습니다.

| 상황 | 맡는 곳 |
|---|---|
| 필요 발주량 · 배송비 포함 총액 계산 | Spring |
| 주 거래처 확인 · 허용된 대안 탐색 | LangGraph + 조회 도구 |
| 쿠폰 조건 · 레시피 초안 생성 | Python AI |
| 쿠폰 손익 · 예산 · 재고 충돌 검증 | Spring |
| 검증 실패 내용을 받아 후보 수정 | LangGraph |
| 주문 승인 · 승인 버전 · 매장 소유권 확인 | Spring |
| 인증을 기다렸다가 작업 재개 | LangGraph (재개할 때 Spring이 권한 · 승인 · 조건을 다시 검증) |
| 쇼핑몰 화면 조작 (검색 · 상품 확인 · 장바구니 · [주문하기]) | LangGraph + 실행기 브라우저 도구 |
| 주문서와 승인 범위 대조 | 실행기 고정 코드 |
| 결제 | 사장님 (쇼핑몰 화면) |
| 확인된 주문 · 결제 · 입고 결과 저장 | Spring |

## 상태 저장 위치

| 저장 대상 | 관리 위치 |
|---|---|
| 제안 버전 · 승인 범위 · 주문 · 결제 · 입고 | Spring 업무 DB |
| AI 작업의 기준 기록 (매장 · 요청자 · 상태 · 현재 단계 · 보고 순번 · 결과 제안) | Spring 업무 DB `ai_job` ([DB 규칙](db.md#ai-작업-기록-ai_job)) |
| 워커 내부의 작업 접수 · 선점 · 기한 · 전달 이벤트 | Python 영속 작업 등록부 |
| 현재 단계 · 중간 결과 · 반복 횟수 · 재개 위치 | LangGraph 체크포인트 |
| 브라우저 명령 처리 여부 · 실행 상태 | 실행기 메모리 (`ai/executor/commands.py`). 처리 중인 명령과 성공한 주문서 결과만 기억하고, 실행기를 다시 띄우면 사라진다 (그 뒤 같은 명령이 다시 오면 새로 처리한다). 같은 명령을 다시 받았을 때의 처리는 [실행기 계약](../../contracts/executor/README.md#같은-명령-재전송) |
| 쇼핑몰 연결 토큰 원문 | Spring 이 암호화해 Redis 에 둔다 (토큰 만료와 같은 TTL). DB 에는 `auth_ref` 만 둔다 |
| 명령 전용 토큰 | Spring Redis 에 해시와 범위(명령 · 매장 · 쇼핑몰)만 둔다 (명령 만료와 같은 TTL, #465). 원문은 실행기 · AI 워커에만 간다 |

세 저장소를 하나로 묶는 분산 트랜잭션은 없습니다. 복구할 때는 서로 대조합니다 ([AI 규칙 상태 저장 · 재개](ai.md#상태-저장--재개)).

## 수요 예측

```
ml/에서 학습 · 검증
→ 검증된 모델 배포
→ FastAPI가 모델을 불러와 예측
→ Spring이 결과를 검증 · 저장
→ 재고 · 미입고 · 배송 조건을 반영해 발주량 계산
```

- 학습과 예측 서비스를 나눈다. 요청마다 학습하지 않는다.
- 예측 응답에는 모델 버전과 데이터 기준 시각을 넣는다. 예측 판매량을 그대로 최종 발주량으로 쓰지 않는다.
- 실행 방식(Spring 스케줄러가 호출 · 저장) · 입력(날씨는 모델 입력이 아님. 공휴일 · 매장 일정 · 휴무는 입력) · 장애 시 처리는 [AI 규칙 수요 예측](ai.md#수요-예측)에 있다.

## 배포 범위

- Python API · 워커는 **Spring과 같은 서버에 컨테이너로 함께** 띄운다. 따로 서버를 두지 않는다.

  | | dev | prod |
  |---|---|---|
  | 띄우는 곳 | dev EC2 1대의 Docker Compose (`ai-api` · `ai-worker`) | 앱 서버(ASG)마다 CodeDeploy가 띄우는 컨테이너 (`nansogong-ai-api` · `nansogong-ai-worker`) |
  | 서로 부르는 주소 | `http://ai-api:8000` · `http://app:8080` | `http://nansogong-ai-api:8000` · `http://nansogong-api:8080` (도커 네트워크 `nansogong`) |
  | 작업 저장소 | 온프레미스 DB의 `ai` 스키마 | RDS의 `ai` 스키마 |
  | 워커 수 | 1개 | 앱 서버 수만큼 (ASG 2~4대) |
  | 배포 | `infra/dev/update.sh` | `.github/workflows/deploy-prod.yml` → `infra/codedeploy/deploy-prod.sh` (main 최신 기준, 마지막 배포와 달라진 것만. 서버 · AI 이미지 짝 → 화면 순서, 머지당 승인 1번) |

- 브라우저 실행기는 앱 서버와 **따로 EC2 1대**에 컨테이너로 띄운다. 한 번에 브라우저 하나만 돈다. 실행기 코드 · 이미지는 `ai/executor/` · `ai/Dockerfile.executor` (#555), 서버(EC2 · 보안 그룹 · 역할) · 배포 스크립트는 #467.

  | | dev (`infra/cloudformation/dev.yml`) | prod (`infra/cloudformation/prod.yml`) |
  |---|---|---|
  | 띄우는 곳 | 실행기 EC2 1대 (기본 VPC, 공인 IP 로 밖에 나감) | 실행기 EC2 1대 (AZ A private 서브넷, ASG 밖). 고장 나면 EC2 자동 복구 |
  | 들어오는 연결 | dev 서버 → 10000 | 앱 서버(Spring · AI 워커) → 10000 |
  | 나가는 연결 | dev 서버 8080 (Spring `/executor/**`) · HTTPS 443 | HTTPS 443 만 (NAT A). Spring 은 외부 ALB `https://<ApiDomainName>/executor/**` 로 부른다 (NAT A 고정 IP 에서 온 `/executor/*` 만 통과) |
  | DB · Redis | 닿지 않는다 | RDS · ElastiCache 보안 그룹에 넣지 않는다 |
  | 권한 | ECR 받기 · 로그 쓰기 · SSM 접속. Secrets Manager 권한 없음 | 같음 + 배포 묶음 S3 읽기 |
  | 배포 | `dev` 머지 때 SSM 원격 실행 (`infra/executor/run.sh`) | 앱과 따로인 CodeDeploy 배포 그룹 (앱 배포가 진행 중인 주문의 브라우저를 끄지 않게) |

  - 메타데이터(IMDS) hop limit 1 을 실행기 EC2 에만 건다. 컨테이너(브라우저) 안에서는 IAM 역할을 쓸 수 없다. 실행기는 쇼핑몰 쿠키 · 연결 토큰을 보관하지 않는다 (명령마다 받는 방식은 [미정 사항](#미정-사항)의 연결 토큰 보관).
  - 실행기는 HTTP 10000(`EXECUTOR_PORT`)에서 받고, Spring 은 `SPRING_BASE_URL` 의 `/executor/**` 로 부른다 ([Spring 과 실행기](#전체-요청-흐름)). Spring · AI 워커는 `EXECUTOR_BASE_URL` 로 실행기를 부른다 (dev · prod 값은 [비밀값 목록](../../infra/secrets/README.md)).
- Python API · DB · Redis 포트를 인터넷에 공개하지 않는다. 내부 요청에는 서비스 인증과 작업 범위 검증을 적용한다. 워커는 ALB를 거치지 않고 같은 서버의 Spring을 부른다.
- 매장당 실행기 변경 명령은 1개로 제한한다. 워커는 여러 개가 같은 작업 저장소를 나눠 쓴다. 한 작업은 선점 · 기한으로 한 워커만 처리하고, 기한이 지나면 다른 워커가 체크포인트에서 이어 간다 ([DB 규칙 AI 작업 저장소](db.md#ai-작업-저장소-ai-스키마)).
- 정기 작업은 Spring `@Scheduled` + ShedLock(Asia/Seoul)으로 시작한다. LangGraph가 스케줄러를 대신하지 않는다.

## 금융 안내 시연

- 현재 자금 계획의 계산은 Spring sales 영역이 담당한다. 실제 저장 정산·비용·매출 예측과 입력 잔액을 사용하며 [매장 자금 계획](domain.md#매장-자금-계획)을 따른다. 이전 독립 시연 API는 호환용으로 남고 현재 화면에서 호출하지 않는다.
- AI는 확정된 계산 결과의 설명만 담당하며 계산값·상품 후보를 결정하지 않는다. 내부 API·실행 흐름의 계약 상태는 [미정 사항](#미정-사항)을 따른다.

## 미정 사항

| 항목 | 상태 |
|---|---|
| 금융 안내 AI 설명의 Spring ↔ Python 내부 API·실행 흐름 | 미정. 별도 계약 확정 전까지 미구현이며 계산·후보 선택의 책임은 [금융 안내 시연](#금융-안내-시연)을 따른다 |
| 실제 웹 조작을 별도 실행기가 담당 | 설계에 반영 |
| 실행기 위치 · 형태 | 결정: dev · prod 각각 전용 EC2 1대의 Playwright 컨테이너, 별도 보안 그룹 ([배포 범위](#배포-범위)). 구현은 #462 |
| 실행기 포트 · 서로의 주소를 아는 방법 | 결정: 실행기 10000(`EXECUTOR_PORT`), 실행기 → Spring 은 `SPRING_BASE_URL` 의 `/executor/**` (dev = dev 서버 8080, prod = 외부 ALB `https://<ApiDomainName>`, #467), AI 워커 → 실행기는 `EXECUTOR_BASE_URL` (#555), Spring → 실행기도 같은 `EXECUTOR_BASE_URL` (#408) |
| 주문 상대 쇼핑몰 | 결정: 데모 쇼핑몰 (#457). 실제 쇼핑몰(쿠팡 등) 주문은 하지 않는다 (약관 · 자동화 차단 문제) |
| 쇼핑몰 연결(로그인) 방식 | 결정: 데모 쇼핑몰의 "난소공과 연결하기"(OAuth 흉내)로 연결 토큰을 받는다. 비밀번호는 저장하지 않는다. 돌아갈 주소는 연결할 때 등록한다 (#457) |
| 연결 토큰 보관 | 결정: Spring 이 암호화해 Redis 에 둔다 (토큰 만료와 같은 TTL). DB 에는 `auth_ref` 만 둔다 (#457). 암호화 키는 기존 `CREDENTIAL_ENCRYPTION_KEY` (AES-256-GCM, #465). 실행기는 명령 전용 토큰으로 `/executor/commands/{id}/mall-session` 에서 받는다 ([쇼핑몰 연결](domain.md#쇼핑몰-연결)) |
| 연결 만료 · 재연결 | 결정: 실행기가 `NEEDS_AUTH` 로 멈추면 Spring 이 연결을 `EXPIRED` 로 두고 주문서를 주문 대기로 되돌린다. 사장님이 쇼핑몰을 다시 연결한 뒤 [주문서 만들기]를 다시 누른다. 작업을 이어 가지 않는다 (#457 · #408) |
| 결제 | 결정: 실행기 · AI 는 결제하지 않는다. 사장님이 주문서 링크로 쇼핑몰 화면에서 직접 결제한다 (#457) |
| Spring ↔ Python 내부 API 경로 · 인증 방식 | 인증 결정: 방향별 토큰 `X-Internal-Token` (Python → Spring `INTERNAL_API_TOKEN`, Spring → Python `AI_SERVICE_TOKEN`). 두 토큰은 **서로 다른 값**을 쓴다 (한쪽이 새어도 반대 방향은 지켜지게). `/internal/**` 는 밖에서 닿지 않게 막는다. 경로: 레시피 초안 4개 확정 (`contracts/recipe-draft/`), 나머지는 기능별 `request` 이슈에서 확정 |
| Python 프로젝트 폴더 · 라이브러리 버전 | 폴더 `ai/` (Python 3.12 · FastAPI, `ai/requirements.txt`). LangGraph · 모델 SDK 버전은 연결 확인 후 고정 |
| 작업 등록부 · 체크포인트 표 구조 | 결정 ([DB 규칙 AI 작업 저장소](db.md#ai-작업-저장소-ai-스키마)) |
| 실행기 명령 기록 표 구조 | 결정: 표를 두지 않는다. 실행기는 DB · Redis 에 닿지 않아 메모리에 둔다 ([상태 저장 위치](#상태-저장-위치), #462). 실행기가 서버에서 돌아 기기 등록은 없다 |
| 실행기 명령 · 결과 메시지 모양 | 결정 ([contracts/executor](../../contracts/executor/README.md), #459) |
| 실행기 명령 전달 방식 | 결정: Spring 이 실행기에 보낸다. 실행기는 받았음만 바로 답하고 끝나면 결과를 보낸다. 받지 못했으면 Spring 이 명령 만료 전에 다시 보낸다 (#457) |
| AI 워커 ↔ 실행기 | 결정: 명령 전용 토큰. Spring 이 명령마다 발급하고, 명령 만료 + 10분까지 그 명령 · 매장 · 쇼핑몰에만 쓴다 (#457 · #408). 워커는 `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` 으로 받는다 ([주문서 AI 작업 계약](../../contracts/purchase-execute/README.md)). 브라우저 도구의 모양은 [브라우저 도구 계약](../../contracts/browser-tools/README.md) (#461 · #462) |
| 수요예측 입력: POS 연동이 둘 이상인 매장의 수집 시작 기준 | 미정 ([예측 계약](../../contracts/forecast/README.md#요청)) |
| 수요예측 입력: POS 연동이 둘 이상인 매장의 `completeThrough` 기준 | 결정: 해제하지 않은 모든 POS의 가장 이른 완료일. 대상이 없거나 하나라도 미확인이면 조회 불가 ([판매 수집 완료일](domain.md#판매-수집-완료일)) |
| 수요예측 입력: 판매 수집이 멈췄을 때 분석 기간 끝과 예측 시작 사이 빈 날의 상한 | 결정: 예측 끝 날짜 ≤ `historyTo` + 14일 (#201, [예측 계약](../../contracts/forecast/README.md#요청)) |
| 수요예측 정기 재학습 (새 매장 · 메뉴를 모델에 넣기, 모델 파일을 S3 로 옮기기) | 미정. 그 전까지 학습에 없던 매장 · 메뉴는 기준값으로 예측 ([AI 규칙 수요 예측](ai.md#수요-예측)) |

서버 작업 흐름에는 인증 필요 · 사용자 개입 · 재개를 이어 붙일 접점만 마련합니다. 미정 항목을 추측해서 구현하지 않습니다. 결정이 나면 이 표를 고치고, 진행 상황은 GitHub Issue로 관리합니다.

현재 완료 기준은 **데모 쇼핑몰에서 발주 신청 → 품목 제안 → 승인 → 주문서 만들기 → 사장님 결제 → 결제 확인이 이어지는 것**입니다.
