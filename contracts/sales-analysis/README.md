# 매출 AI 원인 분석 · 운영 제안 계약 예시 (#247)

Python AI 워커 ↔ Spring 이 매출 분석(운영 분석 `OPERATIONS_ANALYSIS`, `scope: SALES`)에서 주고받는 JSON 예시입니다. Java(`SalesAnalysisContractTest`)와 Python(`ai/tests/test_sales_analysis_contracts.py`)이 이 파일로 모양을 검증합니다. Python 은 `sales` 안쪽 묶음(`period` · `sales` · `profit` 등)의 칸을 보지 않습니다 (받은 그대로 프롬프트에 넣는다).
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `job.input.json` | COMBINED: Spring → Python `POST /jobs`의 `input` | `Map` (`SalesPeriods.requestParams`) |
| `diagnosis-job.input.json` | DIAGNOSIS: `POST /jobs/sales-staged`의 `input` | `Map` (`SalesWorkflow.addParams`) |
| `actions-job.input.json` | ACTIONS: `POST /jobs/sales-staged`의 `input` | `Map` (`SalesWorkflow.addParams`) |
| `result.request.json` | `POST /internal/ai-jobs/{jobId}/analysis-result` 요청 · 응답 | `AgentSalesAnalysisResult` |
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/sales-analysis-context` 응답 | `AgentSalesAnalysisContextResponse` (`sales` = 매출 쪽 `SalesAnalysisContextResponse`) |

## 흐름

1. 단계별 시작·조회는 `…/agent/sales-analysis/staged`를 쓰며 단계·주제·기준 진단을 함께 보낸다. 단계 없는 통합 계약은 기존 `…/agent/sales-analysis`를 유지한다. 새 작업은 202, 같은 업무가 진행 중이면 그 작업을 200으로 돌려준다.
2. `stage: DIAGNOSIS`는 원인 최대 세 개만 생성한다. `actions`는 빈 배열이다. 키는 기존 기간 키 뒤에 `:d`를 붙이며 최대 52자다.
3. 원인·운영 제안 화면 이동과 요청 시점은 [프론트 규칙](../../docs/rules/frontend.md#매출-ai-원인-분석--운영-제안)을 따른다. 전체 주제는 발주·쿠폰·메뉴 세 유형을 모두 보낸다.
4. `stage: ACTIONS`와 `actionTypes`·`diagnosisJobId`로 운영 제안을 별도 요청한다. 같은 사장님·매장·기간의 완료된 DIAGNOSIS만 기준으로 사용할 수 있다. `causes`는 빈 배열이며 선택 주제의 제안과 필요한 REVIEW만 저장한다.
5. 제안 키는 `sales-actions:{diagnosisJobId}:{주제 약자}`다. 주제는 PURCHASE·COUPON·MENU 순으로 정규화한 P·C·M이며 기준 진단 버전과 주제가 같으면 같은 업무다. 키는 64자 이하다.
6. 단계 생략 또는 `COMBINED`는 기존 기간 키와 통합 결과를 유지한다. 단계·주제가 다른 결과를 서로 재사용하지 않는다.
7. Python은 맥락의 `workflow`로 단계·선택 주제·기준 진단을 읽고 생성·수치 검사 후 결과를 저장한다. 결과 없이 SUCCEEDED로 보고할 수 없다.
8. 조회 GET에도 POST와 같은 단계·주제·기준 진단을 넣는다. 응답 모양은 기존 `{ result, resultJobId, resultFinishedAt, runningJob, stale }`다. 결과가 없으면 null이며 화면은 실제 작업 상태만 표시한다.

### 단계별 작업 입력

| 칸 | 계약 |
|---|---|
| `stage` | COMBINED(생략 기본값), DIAGNOSIS, ACTIONS |
| `actionTypes` | ACTIONS에만 필수. PURCHASE·COUPON·MENU 중 하나 이상, 최대 세 개. 중복을 제거하고 enum 순서로 정규화한다 |
| `diagnosisJobId` | ACTIONS에만 필수인 양수. 같은 사장님·매장·분석/비교 기간이며 완료·결과 저장된 DIAGNOSIS 작업이어야 한다 |
| `workflow` | 맥락 응답의 `{ stage, actionTypes, diagnosisJobId, diagnosisCauses }`. Spring이 저장된 작업·진단에서 채우며 브라우저가 원인 문장을 보내지 않는다 |

`diagnosis-job.input.json`과 `actions-job.input.json`은 새 두 단계 입력 예시다. 통합 입력 예시는 `job.input.json`을 유지한다.

## 단계별 워커 호환성

- 브라우저도 단계별 요청을 Spring의 `/agent/sales-analysis/staged`로만 보낸다. 이전 Spring은 이 경로가 없어 404로 끝나며 선택한 범위를 잃은 통합 유료 호출을 시작하지 않는다.
- 단계별 작업은 `POST /jobs/sales-staged`로 접수한다. 이전 API에는 이 경로가 없어 404로 실패하며 입력을 조용히 COMBINED로 바꾸지 않는다. 기존 통합 작업은 `POST /jobs`를 유지한다.
- 단계별 맥락 GET은 `X-Sales-Workflow-Version: 1` 헤더가 필수다. 헤더가 없거나 다른 버전이면 Spring은 자료 조회·LLM 호출 전에 `409 AGENT_JOB_CONFLICT`로 거절한다. 통합 COMBINED는 이전 헤더 없는 호출을 유지한다.
- 워커는 접수한 단계·선택 주제·기준 진단을 체크포인트에 보관하고 맥락의 `workflow`와 대조한다. 단계별 요청에서 구버전 Spring이 workflow를 생략·null로 주거나 다른 값을 주면 `SPRING_REJECTED`로 끝내며 LLM을 부르지 않는다. COMBINED는 workflow 생략·null을 이전 통합 계약으로 처리한다.
- Python 내부 대기 상태는 `PENDING_SALES_V1`·`RUNNING_SALES_V1`이다. 이전 워커의 PENDING/RUNNING 선점·회수 SQL에 이 작업이 보이지 않아 호환 워커만 처리한다. API에서는 기존 PENDING/RUNNING으로 변환한다. `0002-isolate-staged-sales-queue.sql`을 새 API·워커 시작 전에 적용하며 기존 미완료 단계별 행도 변환한다.
- 단계별 체크포인트의 thread_id는 `sales-staged/1:{jobId}`다. 이전 워커의 `{jobId}` 공간과 분리한다. 이전 워커가 단계별 작업을 선점해도 새 체크포인트를 이어 실행할 수 없으며 새로 맥락을 읽다가 거절되어 `SPRING_REJECTED`로 끝난다. 호환 워커가 없는 배포를 성공으로 가장하지 않는다.
- 프론트·백엔드·AI API·워커는 함께 반영한다. 롤백 전 신규 단계 요청을 차단하고 Python 등록부의 단계별 PENDING/RUNNING 작업 및 미전달 보고가 모두 정리됐는지 확인한다. Spring의 완료 상태만으로 Python 작업 종료를 판단하지 않는다.

롤백은 순차 교체 방식으로 진행하지 않는다. 담당자는 다음 순서를 지킨다.

1. 공개 단계별 시작 경로를 차단하고 이미 처리 중인 접수 HTTP 요청이 모두 끝날 때까지 기다린다. AI 접수 API도 정상 종료하여 모든 접수 프로세스의 종료를 확인한다.
2. 호환 워커와 Spring 내부 결과·보고 API를 유지하여 Python의 대기·진행 작업 및 보고를 정리한다.
3. **모든 호환 워커를 정상 종료하고 프로세스 종료를 확인한다.** lease가 만료된 이전 실행자도 포함한다. 실행 중인 노드가 끝나지 않았으면 종료 확인을 기다린다.
4. 접수자와 실행자가 모두 멈춘 상태에서 아래 값이 `0`인지 확인한 뒤 Spring·AI API·워커를 함께 롤백한다. `0`이라는 단일 조회만으로 작업 중지가 확인되는 것은 아니다. 남은 작업·보고가 있거나 프로세스 종료를 확인하지 못하면 롤백하지 않는다.

```sql
SELECT count(*) AS unsettled_staged_jobs
FROM ai.job j
WHERE j.input->>'stage' IN ('DIAGNOSIS', 'ACTIONS')
  AND (j.status IN ('PENDING', 'RUNNING', 'PENDING_SALES_V1', 'RUNNING_SALES_V1')
       OR (j.status <> 'CANCELED' AND EXISTS (
           SELECT 1 FROM ai.job_report r WHERE r.job_id = j.job_id AND r.sent_at IS NULL)));
```

## 작업 입력 `job.input.json`

- `scope`: 항상 `SALES`. 홈 운영 분석은 `HOME` ([홈 분석 계약](../home-analysis/README.md)).
- `from` · `to` · `compareFrom` · `compareTo`: 시작 요청의 기간 그대로 (`yyyy-MM-dd`). 비교 기간이 없으면 둘 다 `null`.
- 기간 규칙은 매출 보기와 같다: 시작 ≤ 끝, 양 끝 포함 최대 366일, 비교 기간은 둘 다 넣거나 둘 다 뺀다. 두 기간 모두 어제(한국 날짜)까지만이다 (작업 입력에 오늘은 들지 않는다). 어기면 시작 API 가 `400 INVALID_REQUEST`.

## 결과 `result.request.json`

| 칸 | 뜻 · 규칙 |
|---|---|
| `dataAsOf` | 맥락에 반영된 매출 · 비용 자료의 기준 시각 (맥락 `sales.dataAsOf` 그대로, offset 포함). 오래된 결과 판단에 쓴다. 저장 때 지금 값과 대조하지 않는다 (분석 도중 판매가 들어와도 저장되고, 조회에서 `stale` 로 보인다) |
| `period` · `comparePeriod` | 작업 입력의 기간과 같아야 한다 (다르면 400). 비교 기간이 없으면 `comparePeriod: null` |
| `causes[]` | 최대 5개. `observed` 화면에 보일 한 문장 (1 ~ 200자), `basis` 비교 기준 · 자료 (1 ~ 200자), `kind` |
| `causes[].kind` | `OBSERVED` 서버 수치로 확인한 변화 · `POSSIBLE` 함께 나타난 요인 (원인으로 단정하지 않는다) |
| `actions[]` | 최대 5개. `type` · `title` (1 ~ 100자) · `reason` (1 ~ 300자) · `suggestionId` |
| `actions[].type` | `PURCHASE` · `COUPON` · `MENU` · `REVIEW`(자료 확인 · 보완) |
| `actions[].suggestionId` | 맥락으로 받은 이 매장의 제안 번호. 새 제안이 필요하면 `null` (분석은 제안을 새로 만들지 않는다). `REVIEW` 는 항상 `null` |
| `causes[].category` · `actions[].category` | 분석 분류 (#304). 회원이 분류별로 끄면 화면이 그 분류의 원인 · 제안을 숨긴다. [아래 값](#분석-분류-category) 중 하나. 저장할 때 필수다 (없거나 모르는 값이면 400). 이 칸을 넣기 전에 저장된 결과는 조회할 때 `null` 이다 (저장된 값을 읽을 때는 검사하지 않는다) |
| `missing[]` | 부족한 자료 코드. 맥락의 `missing` 을 그대로 옮긴다 (최대 50개). [아래 코드](#부족한-자료-코드-missing)가 아니면 400 |

- 개수 · 글자 수 한도는 화면 팝업 크기에 맞춘 가정이다. 화면 연결(#215)에서 바꿀 수 있다.
- 분석 기간의 판매 자료를 받은 날(`sales.period.receivedDays`)이 0이면 원인은 비우고 REVIEW 외의 제안은 코드 검사에서 거절한다. 원인 진단 단계의 actions는 계속 빈 배열이다. 비교 기간이 없거나 비교 기간만 `receivedDays` 가 0이면 기간 증감은 설명하지 않고 분석 기간만 설명한다.
- 문장 속 숫자는 **맥락에 있는 값만** 쓴다 (증감률 등은 Spring 이 계산해 맥락에 넣는다). Python 이 저장 전에 검사한다. 절약 시간 · 효과 수치를 만들지 않는다.
- Spring 검증: 작업이 운영 분석 · 진행 중 · `scope: SALES` 인지(아니면 409), 기간이 같은지(400), `suggestionId` 가 이 매장의 같은 유형 제안인지(400. `PURCHASE` → 발주, `COUPON` → 쿠폰, `MENU` → 메뉴). **제안의 상태는 보지 않는다**: 분석 도중 사장님이 승인할 수 있어서다. 화면 조회가 지금 상태(`suggestionStatus`)를 함께 준다.
- 같은 작업이 다시 보내면 새로 저장하지 않고 **처음 저장한 결과**를 200 으로 돌려준다 (응답 유실 후 재시도).

### 분석 분류 (`category`)

Java 타입 `AgentSalesAnalysisResult.AnalysisCategory`.

| 값 | 뜻 |
|---|---|
| `SALES_TREND` | 매출 추이 (매출 · 주문 수 · 객단가 · 요일별 변화, 메뉴 제안) |
| `COST_LABOR` | 비용 · 인건비 (원가 · 운영 비용 · 예상 이익) |
| `PROMOTION` | 프로모션 (쿠폰) |
| `PURCHASE_INVENTORY` | 발주 · 재고 |
| `CASH_FLOW` | 자금 흐름. **지금은 쓰지 않는다**: 맥락에 입출금 자료가 없다. 자료가 맥락에 들어오면 Python 이 쓰기 시작한다 |

- 운영 제안의 분류는 `type` 으로 정해진다: `PURCHASE` → `PURCHASE_INVENTORY`, `COUPON` → `PROMOTION`, `MENU` → `SALES_TREND`. `REVIEW` 는 확인할 자료에 따라 다르다 (판매 기록 → `SALES_TREND`, 원가 · 비용 입력 → `COST_LABOR`). Python 이 저장 전에 검사한다. Spring 은 검사하지 않는다.
- 원인 설명의 분류는 내용에 따라 Python(LLM)이 고른다. 인력 이야기는 `COST_LABOR` 다.

## 화면 조회

- `result`: 같은 업무 키의 가장 최근 `SUCCEEDED` 결과 (없으면 `null`). `actions[]` 마다 `suggestionStatus`(그 제안의 지금 상태, 없으면 `null`)가 붙는다.
- `category`: `causes[]` · `actions[]` 모두 저장한 값이 그대로 나온다 (#304 전에 저장된 결과는 `null`). 회원이 꺼 둔 분류의 원인 · 제안은 빠지고, 꺼 둔 분류는 응답의 `disabledCategories` 에 있다. `category` 가 `null` 인 항목은 끌 수 없어 항상 남는다 ([도메인 규칙 매출 AI 원인 분석](../../docs/rules/domain.md#매출-ai-원인-분석--운영-제안-247) 10).
- `runningJob`: 진행 중 작업 (없으면 `null`). 진행 상태는 `GET …/agent/jobs/{jobId}` 로 본다.
- 서버는 기존 결과를 보관한다. 화면은 저장된 진단의 재분석 버튼을 제공하지 않는다.
- `stale`: 결과를 만든 뒤 매출 · 비용 자료가 바뀌었으면 `true` (매출 쪽 `SalesAnalysisContextService.dataAsOf` > `result.dataAsOf`). 자료가 하나도 없거나 결과가 없으면 `false`. 화면은 자료 변경 안내와 저장된 결과를 표시한다.

## 맥락 `context.response.json`

- 운영 분석 · `scope: SALES` · 진행 중 · 요청자가 있는 작업만 읽을 수 있다 (아니면 `409 AGENT_JOB_CONFLICT`, 작업이 없으면 `404 AGENT_JOB_NOT_FOUND`).
- `sales`: 매출 쪽 맥락 그대로다. 두 기간의 매출 · 일별 · 요일별 하루 평균, 원가 · 비용 · 예상 이익, 증감(금액 · 증감률 · %p), 부족한 자료. 증감률 · 비율은 Spring 이 계산한 값이고, 문장 속 숫자는 이 값만 쓴다. 칸 뜻은 [domain.md 도메인 사이 메서드 계약](../../docs/rules/domain.md#도메인-사이-메서드-계약)의 매출 `SalesAnalysisContextService` 행에 있다.
- 증감 칸의 이름 · 모양은 Python 의 증감 방향 검사가 그대로 읽는다 (`-25.0` 인데 "25% 늘었습니다"를 잡는다): 이름이 `Change` 로 끝나는 칸 아래의 `amount` · `rate`, 이름이 `RatePoint` 로 끝나는 칸. 증감 칸을 더하거나 이름 · 안쪽 모양을 바꾸면 같은 PR 에서 Python 검사(`ai/app/graphs/sales_analysis.py` 의 `_numbers`)도 고친다. 이 이름 규칙을 따르는 칸이 바뀌면 Python 테스트가 걸리지만, 다른 이름으로 더한 증감 칸은 테스트도 검사도 알지 못한다.
- `sales.dataAsOf`: 결과의 `dataAsOf` 에 그대로 옮긴다. 자료가 하나도 없는 매장이면 맥락을 읽은 시각이다.
- `pendingSuggestions[]`: 이 매장의 검토 대기(`PENDING`) 발주 · 쿠폰 · 메뉴 제안, 사장님 제안 목록 순서(긴급도 → 표시 순서 → 최근)로 최대 20개. 결과의 `actions[].suggestionId` 는 이 번호만 쓴다.

## 부족한 자료 코드 (`missing`)

맥락의 `sales.missing` 을 결과의 `missing` 에 그대로 옮긴다. 받지 못한 날짜는 코드에 넣지 않고 `sales.period.notReceivedDates` · `sales.comparePeriod.notReceivedDates` 로 준다. Java 타입 `SalesAnalysisMissing`.

| 코드 | 뜻 |
|---|---|
| `SALES_NOT_RECEIVED` | 분석 기간 중 판매 자료를 받지 못한 날이 있다 |
| `MATERIAL_COST_UNCONFIRMED` | 분석 기간에 원가를 알 수 없는 판매가 있다 → 재료 원가 · 원가율 · 예상 이익이 `null` |
| `EXPENSE_UNCONFIRMED` | 분석 기간에 걸친 달 중 비용 입력을 확인하지 않은 분류가 있다 → 입력된 비용 기준 |
| `COMPARE_SALES_NOT_RECEIVED` · `COMPARE_MATERIAL_COST_UNCONFIRMED` · `COMPARE_EXPENSE_UNCONFIRMED` | 비교 기간의 같은 뜻 |

## 주간 조회 · 회원 수신 설정 (Spring 공개 API)

- `GET /api/stores/{storeId}/agent/sales-analysis/weekly`: `status`, `targetPeriod`, `comparePeriod`, `scheduledFor`, `attempts`, `nextRetryAt`, `job`, `analysis`, `fallbackToPreviousResult`, `notification`을 준다. analysis는 기존 공개 결과 응답 모양이며 실제 표시 기간·dataAsOf·stale·resultJobId를 보존한다. 결과가 없으면 analysis는 null이다. GET은 AI를 시작하지 않는다.
- notification이 있으면 `{ id: "weekly-sales:{resultJobId}", title, description, to, createdAt }`다. 회원의 제외 분류를 거른 실제 표시 결과에서 요약한다. 표시할 항목이 없으면 null이다. 읽음·지움은 회원·매장별 브라우저 저장소에서 버전 번호로 관리한다.
- 기존 `GET`·`PUT …/settings`: `{ disabledCategories: [], mode: "BALANCED" }`. mode는 BALANCED·SALES_FOCUSED이며 처음은 BALANCED, PUT에서 생략하면 기존 값을 유지한다. 매출 위주는 표시 순서만 바꾼다.
- 일정·대상·재시도·상태 값은 [업무 규칙](../../docs/rules/domain.md#매출-ai-원인-분석--운영-제안-247)을 따른다. 주간 생성은 기존 COMBINED 작업·입력·결과를 그대로 사용한다. Python에 회원별 모드를 보내거나 별도 작업·그래프를 만들지 않는다.
