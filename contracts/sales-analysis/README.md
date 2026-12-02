# 매출 AI 원인 분석 · 운영 제안 계약 예시 (#247)

Python AI 워커 ↔ Spring 이 매출 분석(운영 분석 `OPERATIONS_ANALYSIS`, `scope: SALES`)에서 주고받는 JSON 예시입니다. Java(`SalesAnalysisContractTest`)가 이 파일로 모양을 검증합니다. Python 계약 테스트는 그래프(#43)를 만들 때 추가합니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `job.input.json` | Spring → Python `POST /jobs` 의 `input` (`ai_job.request_params` 와 같다) | `Map` (`AgentAnalysisService.SalesPeriods.requestParams`) |
| `result.request.json` | `POST /internal/ai-jobs/{jobId}/analysis-result` 요청 · 응답 | `AgentSalesAnalysisResult` |
| (아직 없음) | `GET /internal/ai-jobs/{jobId}/sales-analysis-context` 응답 | 매출 쪽 `SalesAnalysisContextService.context` 가 정해지면 추가 |

## 흐름

1. 사장님이 매출 분석 화면에서 `POST /api/stores/{storeId}/agent/sales-analysis` 로 시작한다. 새로 시작하면 202, 같은 기간 · 비교 기간이 진행 중이면 그 작업을 200. 업무 키 `sales-analysis:{from}-{to}:{compareFrom}-{compareTo}` (날짜 `yyyyMMdd`, 비교 기간이 없으면 끝이 `:none`, 50자).
2. Python 이 `sales-analysis-context` 로 매출 · 비용 · 예상 이익 · 부족한 자료와 이 매장의 검토 대기 제안 목록을 읽는다 (아직 없음).
3. 원인 설명(`causes`)과 운영 제안(`actions`)을 만들어 `analysis-result` 로 저장한다. **한 작업 = 결과 1개.** 원인 분석과 운영 제안을 작업 하나로 만든다.
4. 결과를 저장한 뒤 `SUCCEEDED` 로 보고한다. 결과 없이 `SUCCEEDED` 를 보내면 409 다.
5. 화면은 `GET /api/stores/{storeId}/agent/sales-analysis?from=&to=&compareFrom=&compareTo=` 로 결과를 본다: `{ result, resultJobId, resultFinishedAt, runningJob }`.

## 작업 입력 `job.input.json`

- `scope`: 항상 `SALES`. 홈 운영 분석(#165)은 `HOME` 으로 따로 정한다.
- `from` · `to` · `compareFrom` · `compareTo`: 시작 요청의 기간 그대로 (`yyyy-MM-dd`). 비교 기간이 없으면 둘 다 `null`.
- 기간 규칙은 매출 보기와 같다: 시작 ≤ 끝, 양 끝 포함 최대 366일, 비교 기간은 둘 다 넣거나 둘 다 뺀다. 어기면 시작 API 가 `400 INVALID_REQUEST`.

## 결과 `result.request.json`

| 칸 | 뜻 · 규칙 |
|---|---|
| `dataAsOf` | 맥락에 반영된 매출 · 비용 자료의 기준 시각 (맥락 응답 값 그대로, offset 포함). 오래된 결과 판단에 쓴다 |
| `period` · `comparePeriod` | 작업 입력의 기간과 같아야 한다 (다르면 400). 비교 기간이 없으면 `comparePeriod: null` |
| `causes[]` | 최대 5개. `observed` 화면에 보일 한 문장 (1 ~ 200자), `basis` 비교 기준 · 자료 (1 ~ 200자), `kind` |
| `causes[].kind` | `OBSERVED` 서버 수치로 확인한 변화 · `POSSIBLE` 함께 나타난 요인 (원인으로 단정하지 않는다) |
| `actions[]` | 최대 5개. `type` · `title` (1 ~ 100자) · `reason` (1 ~ 300자) · `suggestionId` |
| `actions[].type` | `PURCHASE` · `COUPON` · `MENU` · `REVIEW`(자료 확인 · 보완) |
| `actions[].suggestionId` | 맥락으로 받은 이 매장의 제안 번호. 새 제안이 필요하면 `null` (분석은 제안을 새로 만들지 않는다). `REVIEW` 는 항상 `null` |
| `missing[]` | 부족한 자료 코드. 맥락의 `missing` 을 그대로 옮긴다 (최대 50개, 1 ~ 100자) |

- 개수 · 글자 수 한도는 화면 팝업 크기에 맞춘 가정이다. 화면 연결(#215)에서 바꿀 수 있다.
- 문장 속 숫자는 **맥락에 있는 값만** 쓴다 (증감률 등은 Spring 이 계산해 맥락에 넣는다). Python 이 저장 전에 검사한다. 절약 시간 · 효과 수치를 만들지 않는다.
- Spring 검증: 작업이 운영 분석 · 진행 중 · `scope: SALES` 인지(아니면 409), 기간이 같은지(400), `suggestionId` 가 이 매장의 같은 유형 제안인지(400. `PURCHASE` → 발주, `COUPON` → 쿠폰, `MENU` → 메뉴). **제안의 상태는 보지 않는다**: 분석 도중 사장님이 승인할 수 있어서다. 화면 조회가 지금 상태(`suggestionStatus`)를 함께 준다.
- 같은 작업이 다시 보내면 새로 저장하지 않고 **처음 저장한 결과**를 200 으로 돌려준다 (응답 유실 후 재시도).

## 화면 조회

- `result`: 같은 업무 키의 가장 최근 `SUCCEEDED` 결과 (없으면 `null`). `actions[]` 마다 `suggestionStatus`(그 제안의 지금 상태, 없으면 `null`)가 붙는다.
- `runningJob`: 진행 중 작업 (없으면 `null`). 진행 상태는 `GET …/agent/jobs/{jobId}` 로 본다.
- 다시 분석하면 새 작업이 생기고 이전 결과는 지우지 않는다. 새 결과가 나오기 전까지(실패해도) 이전 결과를 준다.
- 오래된 결과 표시(`stale`: 지금 자료 기준 시각 > `result.dataAsOf`)는 매출 쪽 기준 시각 메서드가 들어온 뒤 추가한다.

## 부족한 자료 코드 (`missing`)

매출 쪽 맥락 메서드가 정한 뒤 이 절에 코드와 뜻을 적는다. 예: `POS_NOT_RECEIVED:2026-11-12` (그날 POS 판매를 받지 못함).
