# 매출 AI 원인 분석 · 운영 제안 계약 예시 (#247)

Python AI 워커 ↔ Spring 이 매출 분석(운영 분석 `OPERATIONS_ANALYSIS`, `scope: SALES`)에서 주고받는 JSON 예시입니다. Java(`SalesAnalysisContractTest`)와 Python(`ai/tests/test_sales_analysis_contracts.py`)이 이 파일로 모양을 검증합니다. Python 은 `sales` 안쪽 묶음(`period` · `sales` · `profit` 등)의 칸을 보지 않습니다 (받은 그대로 프롬프트에 넣는다).
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `job.input.json` | Spring → Python `POST /jobs` 의 `input` (`ai_job.request_params` 와 같다) | `Map` (`AgentAnalysisService.SalesPeriods.requestParams`) |
| `result.request.json` | `POST /internal/ai-jobs/{jobId}/analysis-result` 요청 · 응답 | `AgentSalesAnalysisResult` |
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/sales-analysis-context` 응답 | `AgentSalesAnalysisContextResponse` (`sales` = 매출 쪽 `SalesAnalysisContextResponse`) |

## 흐름

1. 사장님이 매출 분석 화면에서 `POST /api/stores/{storeId}/agent/sales-analysis` 로 시작한다. 새로 시작하면 202, 같은 기간 · 비교 기간이 진행 중이면 그 작업을 200. 업무 키 `sales-analysis:{from}-{to}:{compareFrom}-{compareTo}` (날짜 `yyyyMMdd`, 비교 기간이 없으면 끝이 `:none`, 50자).
2. Python 이 `sales-analysis-context` 로 매출 · 비용 · 예상 이익 · 부족한 자료와 이 매장의 검토 대기 제안 목록을 읽는다.
3. 원인 설명(`causes`)과 운영 제안(`actions`)을 만들어 `analysis-result` 로 저장한다. **한 작업 = 결과 1개.** 원인 분석과 운영 제안을 작업 하나로 만든다.
4. 결과를 저장한 뒤 `SUCCEEDED` 로 보고한다. 결과 없이 `SUCCEEDED` 를 보내면 409 다.
5. 화면은 `GET /api/stores/{storeId}/agent/sales-analysis?from=&to=&compareFrom=&compareTo=` 로 결과를 본다: `{ result, resultJobId, resultFinishedAt, runningJob, stale }`.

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
- `category`: `causes[]` 에는 저장한 값이 그대로 나온다. `actions[]` 의 `category` 는 조회 응답(`AgentSalesAnalysisResponse.Action`)에 아직 없다 (#304 회원별 분류 끄기를 만들 때 함께 넣는다).
- `runningJob`: 진행 중 작업 (없으면 `null`). 진행 상태는 `GET …/agent/jobs/{jobId}` 로 본다.
- 다시 분석하면 새 작업이 생기고 이전 결과는 지우지 않는다. 새 결과가 나오기 전까지(실패해도) 이전 결과를 준다.
- `stale`: 결과를 만든 뒤 매출 · 비용 자료가 바뀌었으면 `true` (매출 쪽 `SalesAnalysisContextService.dataAsOf` > `result.dataAsOf`). 자료가 하나도 없거나 결과가 없으면 `false`. 화면은 "다시 분석"을 권한다.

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
