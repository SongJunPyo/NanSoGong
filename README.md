# 난소공

소상공인 사장님을 위한 **AI 매장 운영 에이전트**입니다.

난소공은 POS 판매 데이터와 재고 · 매출 기록을 바탕으로 AI가 발주 · 쿠폰 · 메뉴 · 매출 분석을 제안하고, **사장님이 승인한 일만 실행**합니다.
화면은 모바일 우선 PWA이며, 같은 화면을 Android · iOS 앱과 토스 POS 탭에서도 씁니다.

![난소공 최종 프로젝트 발표](docs/images/final-presentation-cover.png)

## 🛠 기술 스택

| 구분 | 기술 |
|---|---|
| Frontend | React 19, Vite 8, vite-plugin-pwa, Tailwind CSS v4, shadcn/ui, TanStack Query, Zustand, React Router |
| Mobile · POS | Capacitor 8 (Android · iOS 앱), 토스 POS 플러그인 (워커 · 탭 화면) |
| Backend | Java 21, Spring Boot 4, Spring Security + JWT, Spring Data JPA, Flyway, ShedLock |
| Database | PostgreSQL 17 |
| Cache · Session | Redis |
| AI | Python, FastAPI, LangGraph, Claude API, LangSmith |
| ML | LightGBM (수요 예측), Jupyter |
| Browser Automation | Playwright (Chromium) |
| Demo Mall | Next.js 16, Vercel (시연용 가상 쇼핑몰 2곳) |
| Mock | WireMock (외부 API 목업) |
| Test | JUnit 5, Testcontainers, pytest, 계약 테스트 (`contracts/`) |
| CI/CD | GitHub Actions, Amazon ECR, CodeDeploy |
| Infra | AWS (EC2 Graviton · ALB · WAF · RDS · ElastiCache · S3 · CloudFront · CloudFormation · Secrets Manager), Docker Compose |
| Monitoring | Prometheus, Grafana, OpenSearch Dashboards, Slack 알림 |

## 📁 폴더 구조

```
NanSoGong/
├── frontend/     # 사장님 화면 (React PWA)
├── backend/      # 업무 · 승인 API 서버 (Spring Boot)
├── ai/           # AI 서비스 (FastAPI · LangGraph 워커 · 브라우저 실행기)
├── ml/           # 수요 예측 모델 실험 (LightGBM · Jupyter)
├── contracts/    # Spring ↔ Python · 실행기가 주고받는 JSON 예시 (계약 테스트 기준)
├── mobile/       # Android · iOS 앱 (Capacitor)
├── pos-plugin/   # 토스 POS 쿠폰 적용 플러그인
├── pos-tab/      # 토스 POS "난소공" 탭 화면
├── demo-mall/    # 시연용 가상 쇼핑몰 (새벽곳간 · 한바구니)
├── mock/         # 외부 API 목업 (WireMock)
├── infra/        # AWS CloudFormation · 배포 스크립트 · 데모 데이터 · 비밀값 틀
├── monitoring/   # Prometheus · Grafana 설정
└── docs/         # 규칙 · 설계 문서, 원본 자료
```

| 모듈 | 설명 | 로컬 포트 |
|---|---|---|
| [frontend](frontend/) | 사장님 화면. 매장 운영 · AI 제안 검토 · 승인 | 5173 |
| [backend](backend/) | 회원 · 매장 권한, 업무 데이터, 계산, 제안 · 승인 · 주문 기록 | 8080 |
| [ai](ai/README.md) | AI 작업 접수 · 조회 · 재개 API, LangGraph 워커, 수요 예측 API | 8001 |
| [ai 실행기](infra/README.md#브라우저-실행기-playwright--chromium) | 쇼핑몰 화면을 여는 브라우저 실행기 | 10000 |
| [mock](mock/README.md) | 국세청 · 기상청 · 네이버 · POS · 거래처 등 외부 API 목업 | 8089 |
| [ml](ml/README.md) | 수요 예측 실험 (Jupyter) | 8888 |
| [demo-mall](demo-mall/README.md) | AI 발주가 실제로 주문하는 가상 쇼핑몰 | 3100 · 3200 |
| [mobile](mobile/README.md) · [pos-plugin](pos-plugin/README.md) · [pos-tab](pos-tab/README.md) | 앱 · 토스 POS 에서 같은 화면 · 쿠폰 적용 | - |

## 🧭 시스템 구성

```mermaid
flowchart LR
    U[사장님<br/>PWA · 앱 · POS 탭] --> S[Spring Boot<br/>권한 · 계산 · 승인 · 저장]
    T[토스 POS] -->|판매 웹훅 · 쿠폰 플러그인| S
    S <--> A[FastAPI · LangGraph 워커<br/>AI 작업]
    A --> C[Claude API]
    S <-->|명령 · 결과| D[브라우저 실행기]
    A -->|브라우저 도구| D
    D --> M[데모 쇼핑몰]
    S --> DB[(PostgreSQL)]
    S --> R[(Redis)]
```

**Spring은 업무가 맞는지**(권한 · 수량 · 금액 · 승인 · 저장)를, **LangGraph는 어떤 단계를 할지**(조회 · 후보 탐색 · 초안 · 설명)를 맡습니다. 자세한 구조는 [아키텍처](docs/rules/architecture.md)를 봅니다.

## 🏗 주요 도메인

| 도메인 | 설명 |
|---|---|
| 회원 · 인증 | 회원가입, 휴대폰 인증, 로그인 · 로그아웃, 회원정보 |
| 매장 | 사업자 진위확인, 매장 등록 · 전환 |
| 연동 | 토스 POS 연결 · 판매 수집, POS 메뉴 연결, 쇼핑몰 연결 |
| 날씨 · 홈 | 날씨 · 공휴일 · 주변 행사, 홈 브리핑, AI 운영 분석 |
| 품목 · 재고 | 판매 → 재고 차감, 재고 부족 알림, 실사 · 폐기 |
| 발주 · 입고 | 발주 필요량, AI 발주 제안, 쇼핑몰 주문서 만들기, 입고 확정 |
| 쿠폰 | AI 쿠폰 제안, 손익 · 예산 검증, POS 적용, 성과 조회 |
| 메뉴 · 레시피 | 메뉴 · 레시피 관리, 메뉴 분석, 신메뉴 · 메뉴 개선 추천 |
| 매출 · 비용 | 매출 집계, 입출금, 운영 비용, 예상 매출 · 이익, 자금 계획 |
| 에이전트 · 승인 | AI 작업 · 제안 조회, 승인 · 실행 이력, 수요 예측 |

도메인별 URL · 업무 규칙은 [도메인 규칙](docs/rules/domain.md#도메인-목록)에 있습니다.

## 🔐 인증 및 권한

난소공은 Spring Security 기반 **JWT 인증**을 씁니다.

| 항목 | 방식 |
|---|---|
| Access 토큰 (30분) | 화면 메모리에 두고 `Authorization: Bearer` 로 보낸다 |
| Refresh 토큰 (14일) | HttpOnly 쿠키. 세션 상태는 Redis 에 두고, 갱신할 때마다 새 토큰으로 바꾼다 |
| 매장 권한 | 매장 API 는 요청한 회원이 그 매장 주인인지 먼저 확인한다. 다른 매장은 `403` |
| Python AI 워커 → Spring | 내부 API 전용 토큰 (`INTERNAL_API_TOKEN`) |
| Spring → Python AI 서비스 | 반대 방향 전용 토큰 (`AI_SERVICE_TOKEN`) |
| AI 워커 → 브라우저 실행기 | Spring 이 명령 하나에만 쓰도록 발급한 토큰 |

### API 경로 규칙

| 구분 | 경로 | 설명 |
|---|---|---|
| 인증 API | `/api/auth/**` | 회원가입, 로그인, 토큰 갱신 · 로그아웃 |
| 사장님 API | `/api/me`, `/api/stores/{storeId}/**` | 내 정보, 매장별 업무 API |
| POS 연동 | `/api/webhooks/tossplace`, `/api/pos-plugin/**` | 토스플레이스 판매 웹훅, 토스 POS 플러그인 |
| 내부 API | `/internal/**` | Python AI 워커 전용 |
| 실행기 API | `/executor/**` | 브라우저 실행기 전용 |

## 📋 API 응답 포맷

성공 응답은 감싸지 않고 결과를 그대로 돌려줍니다. 생성은 `201`, 삭제는 `204` 입니다.

실패 응답은 HTTP 상태 코드와 함께 업무 오류 코드 · 문구를 돌려줍니다.

```json
{
  "code": "INVENTORY_ITEM_NOT_FOUND",
  "message": "품목을 찾을 수 없습니다: 1"
}
```

전체 API 는 Swagger(`http://localhost:8080/swagger-ui/index.html`)에서 봅니다.

## ✨ 주요 기능

| 기능 | 설명 |
|---|---|
| 매장 연동 | 토스 POS 판매를 자동으로 모으고, POS 메뉴를 앱 메뉴와 연결 |
| 홈 브리핑 | 매출 · 날씨 · 공휴일 · 주변 행사와 AI 운영 분석을 한 화면에 |
| 재고 관리 | 판매한 만큼 레시피대로 재고 자동 차감, 부족 알림, 주간 실사 · 폐기 |
| AI 발주 | 부족한 품목의 필요량 계산 → AI 가 주 거래처 · 대안 쇼핑몰 상품 제안 → 사장님 승인 → 쇼핑몰 주문서 자동 작성 → 입고 확정 |
| AI 쿠폰 | AI 가 쿠폰 조건을 제안하고 손익 · 예산 · 재고를 검증. 승인하면 토스 POS 에 등록 |
| AI 메뉴 | 재료로 레시피 초안, 트렌드 기반 신메뉴 추천, 원가 · 이익 변화에 따른 메뉴 개선 추천 |
| 매출 · 비용 분석 | 매출 집계 · 입출금 · 운영 비용 · 예상 매출 · 이익, 주간 매출 AI 원인 분석 |
| 수요 예측 | LightGBM 으로 품목별 수요 예측 (매일 자동 실행) |
| 승인 · 실행 이력 | AI 제안의 승인 · 반려 · 보류, 실행 결과 확인, 재승인 |
| 금융 안내 (시연) | 매장 자금 계획, 사업자 카드 · 금융 상품 안내 |

## 🧩 핵심 기술 구현

| 기술 | 해결한 문제 | 구현 내용 |
|---|---|---|
| 제안 → 승인 → 실행 분리 | AI 가 주문 · 쿠폰 발행을 혼자 실행하면 사장님 돈이 잘못 나갈 수 있다 | AI 결과는 제안으로만 저장한다. 사장님이 승인한 범위 · 버전을 Spring 이 기록하고, 실행은 별도 작업으로 그 범위 안에서만 한다 |
| Spring ↔ LangGraph 역할 분리 | AI 가 계산한 수량 · 금액은 틀릴 수 있다 | 수량 · 금액 · 손익 계산과 최종 검증은 Spring 이 한다. Python 은 업무 표를 직접 바꾸지 않고 Spring 내부 API 로만 읽고 쓴다. 검증에 실패하면 실패 내용을 AI 에 돌려줘 정해진 횟수 안에서 고친다 |
| LangGraph 체크포인트 | AI 작업 중 서버가 다시 켜지거나 사장님 인증을 기다리면 하던 일이 사라진다 | 진행 단계 · 중간 결과를 PostgreSQL 체크포인트에 저장하고, 멈춘 곳부터 다시 이어서 실행한다 |
| 브라우저 실행기 | API 가 없는 온라인 쇼핑몰에는 자동으로 주문할 수 없다 | Playwright 로 쇼핑몰 화면을 조작해 주문서까지 만든다. 주문서가 승인 범위와 같은지는 AI 의 답이 아니라 고정 코드가 대조한다. 결제는 하지 않고 사장님이 링크로 직접 한다. 실행기는 DB · Redis 에 닿지 않는 별도 서버에서 돈다 |
| 계약 테스트 | Java 와 Python 이 주고받는 JSON 모양이 어긋나도 실행하기 전에는 모른다 | `contracts/` 의 같은 JSON 예시 파일을 Java 테스트와 Python 테스트가 둘 다 검증한다 |
| ShedLock | 서버가 여러 대이면 매일 도는 예약 작업이 서버마다 중복 실행된다 | DB 잠금으로 한 대에서만 실행한다 |
| LangSmith 추적 | AI 가 왜 그렇게 답했는지, 비용이 얼마인지 알 수 없다 | 개인정보를 뺀 모델 호출 · 도구 사용 · 오류 · 사용량을 LangSmith 에 기록한다 |
| 배포 · 롤백 | dev 에서 확인한 것과 prod 가 다를 수 있고, AWS 키가 새면 위험하다 | dev 에서 만든 이미지를 prod 에 그대로 배포한다. AWS 키는 저장하지 않고 OIDC 로 잠깐 권한을 받는다. 배포가 실패하면 CodeDeploy 가 직전 버전으로 되돌린다 |

## 🚀 로컬 실행 방법

### 사전 요구사항

- Docker Desktop (실행해 둔 상태)
- Node.js 22 (`.nvmrc`)
- JDK 21 (서버를 컨테이너 대신 직접 띄울 때만)

### 환경변수 설정

```bash
cp .env.example .env              # Windows PowerShell: copy .env.example .env
# AI 기능을 쓰려면 .env 의 ANTHROPIC_API_KEY 를 넣는다
```

### 실행

```bash
docker compose up -d                          # 서버(8080) + PostgreSQL + Redis + 목업(8089)
cd frontend && npm ci && npm run dev          # 화면 (5173)
docker compose --profile ai up -d --build     # + AI 서비스 (8001)
docker compose --profile ai --profile ai-worker up -d --build  # + AI 워커 (.env 의 AI 칸 필요)
bash infra/demo-data/load.sh local            # 데모 데이터
docker compose down -v && docker compose up -d  # 로컬 DB 초기화
```

로그인한 뒤 http://localhost:5173/dev 에서 서버 · PostgreSQL · Redis · 목업이 모두 `연결됨` 이면 준비 완료입니다.

### 테스트 · 빌드

```bash
cd backend && ./gradlew test                  # 백엔드 (Docker 필요, Testcontainers)
cd frontend && npm run lint && npm run build  # 프론트
cd ai && pytest                               # AI 서비스
```

### 주소

| 주소 | 용도 |
|---|---|
| http://localhost:5173 | 화면 (CORS 때문에 이 주소로) |
| http://localhost:5173/screens | 전체 화면 목록 (로그인 뒤) |
| http://localhost:8080/swagger-ui/index.html | API 문서 |
| http://localhost:8080/api/ping | 서버 · DB · Redis 연결 상태 |
| http://localhost:8089/__admin/requests | 목업이 받은 요청 기록 |
| http://localhost:8001/docs | AI 서비스 API 문서 (`--profile ai`) |

## 🌐 환경 구성

| | local (내 PC) | dev (AWS) | prod (AWS) |
|---|---|---|---|
| 용도 | 개발자 각자 | 팀 통합 확인 · QA | 실제 서비스 |
| 바뀌는 때 | 내 마음대로 | `dev` 에 머지될 때 | `main` 에 머지 + 승인될 때 |
| 구성 | Docker Compose | EC2 1대 + Docker Compose | CloudFront · ALB · WAF · EC2 ASG (Graviton) |
| DB · Redis | Compose 의 PostgreSQL · Redis | 팀 공용 PostgreSQL · 같은 EC2 의 Redis | RDS Multi-AZ · ElastiCache |
| 환경변수 | `.env` | Secrets Manager `nansogong/dev` | Secrets Manager `nansogong/prod` |

AWS 준비 · 배포 · 모니터링은 [infra/README.md](infra/README.md), 환경변수 목록은 [infra/secrets/README.md](infra/secrets/README.md#키-목록)를 봅니다.

## 🔄 브랜치 · CI/CD

각자 **자기 이름 브랜치** → `dev` PR → `main` PR 순서로 합칩니다. PR 은 **Create a merge commit** 으로만 머지합니다 ([브랜치 규칙](AGENTS.md#4-3-브랜치--pr)).

| 워크플로 | PR | `dev` 머지 | `main` 머지 |
|---|---|---|---|
| `backend.yml` | 테스트 | 테스트 → 이미지 빌드 → ECR → dev 갱신 | 테스트 → 이미지 빌드 (dev 에서 만든 것이 있으면 건너뜀) |
| `frontend.yml` | lint + build | 화면 이미지 빌드 → ECR → dev 갱신 | lint + build |
| `ai.yml` | pytest | pytest → 이미지 빌드 → ECR → dev 갱신 | pytest → 이미지 빌드 (dev 에서 만든 것이 있으면 건너뜀) |
| `deploy-prod.yml` | - | - | 바뀐 것만 승인 1번 → CodeDeploy (서버 · AI) → 화면 S3 · CloudFront |

## 📚 문서

| 문서 | 내용 |
|---|---|
| [AGENTS.md](AGENTS.md) | 공통 작업 규칙 (명명 · 커밋 · 브랜치 · 테스트) |
| [docs/rules/](docs/rules/) | 백엔드 · 프론트 · AI · 도메인 · DB · 아키텍처 규칙 |
| [docs/pjt_source/](docs/pjt_source/) | 유저 플로우 · 요구사항 · 표 설계 원본 |
| 폴더별 README | [ai](ai/README.md) · [infra](infra/README.md) · [mock](mock/README.md) · [ml](ml/README.md) · [mobile](mobile/README.md) · [pos-plugin](pos-plugin/README.md) · [pos-tab](pos-tab/README.md) · [demo-mall](demo-mall/README.md) |
| GitHub Issues | 진행 상황 · 일정 · 담당 ([이슈 규칙](docs/rules/issue.md)) |
