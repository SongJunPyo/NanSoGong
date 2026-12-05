# 홈 AI 운영 분석 계약 예시 (#165)

Python AI 워커 ↔ Spring 이 홈 운영 분석(운영 분석 `OPERATIONS_ANALYSIS`, `scope: HOME`)에서 주고받는 JSON 예시입니다. Java(`HomeAnalysisContractTest`)와 Python(`ai/tests/test_home_analysis_contracts.py`)이 이 파일로 모양을 검증합니다. Python 은 `home` 안쪽 묶음(`sales` · `inventory` · `receiving` · `weather` · `upcomingHolidays`)의 모양을 다시 정의하지 않고 받은 그대로 프롬프트에 넣습니다 ([AI 규칙 홈 AI 운영 분석](../../docs/rules/ai.md#홈-ai-운영-분석)).
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같고, 작업 · 결과 저장 방식은 [매출 분석 계약](../sales-analysis/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `job.input.json` | Spring → Python `POST /jobs` 의 `input` (`ai_job.request_params` 와 같다) | `Map` (`AgentHomeAnalysisService.requestParams`) |
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/home-analysis-context` 응답 | `AgentHomeAnalysisContextResponse` (`home` = 홈 쪽 `HomeAnalysisContextResponse`) |
| `result.request.json` | `POST /internal/ai-jobs/{jobId}/home-analysis-result` 요청 · 응답 | `AgentHomeAnalysisResult` |

## 흐름

1. 홈 화면에서 사장님이 `AI 운영 분석` 버튼을 누르면 결과 창을 연다. 결과가 없거나 오래됐거나 실패했을 때 `POST /api/stores/{storeId}/agent/home-analysis` 를 부른다. `refresh=false`는 **오늘 작업이 하나도 없을 때만** 새로 시작한다. 화면 진입만으로 작업을 시작하지 않는다. 사장님이 "다시 분석"을 누르면 `?refresh=true` 로 부르고, 진행 중이 아니면 새로 시작한다. 새로 시작하면 202, 아니면 200. 업무 키 `home-analysis:{yyyyMMdd}` (한국 날짜).
2. Python 이 `home-analysis-context` 로 오늘 매출 · 재고 확인 대상 · 미입고 발주 · 날씨 · 공휴일 · 부족한 자료와 이 매장의 결정 대기 제안을 읽는다.
3. 요약(`summary`) · 처리할 일(`tasks`) · 제안 충돌(`conflicts`)을 만들어 `home-analysis-result` 로 저장한다. **한 작업 = 결과 1개.**
4. 결과를 저장한 뒤 `SUCCEEDED` 로 보고한다. 결과 없이 `SUCCEEDED` 를 보내면 409 다.
5. 화면은 홈 브리핑 `GET /api/stores/{storeId}/home/briefing` 의 `aiAnalysis` 로 결과를 본다 (시작 API 응답도 같은 모양). [아래](#화면-조회-aianalysis)

## 작업 입력 `job.input.json`

- `scope`: 항상 `HOME`.
- `businessDate`: 시작한 한국 날짜 (`yyyy-MM-dd`). 맥락 · 결과가 이 날짜 기준이다. 자정을 넘겨 끝나도 바뀌지 않는다.

## 맥락 `context.response.json`

- 운영 분석 · `scope: HOME` · 진행 중 · 요청자가 있는 작업만 읽을 수 있다 (아니면 `409 AGENT_JOB_CONFLICT`, 작업이 없으면 `404 AGENT_JOB_NOT_FOUND`).
- 홈 공개 응답 전체가 아니라 **필요한 집계 · 기준 시각 · 누락만** 담는다. 사장님 이름 · 연락처 · 주소는 없다.
- 원천 하나를 읽지 못해도 맥락은 200 이다. 그 칸이 `null` 이고 `missing` 에 코드가 있다. **`null` 을 0 으로 쓰지 않는다.**

| 칸 | 뜻 |
|---|---|
| `home.dataAsOf` | 맥락 숫자 · 결정 대기 제안을 바꿀 수 있는 자료가 마지막으로 바뀐 시각 (offset 포함). 홈 쪽 기준 시각과 이 매장 발주 · 쿠폰 · 메뉴 제안(상태와 20개 제한에 관계없이 전부, 결정 포함)의 마지막 생성 · 변경 시각 중 늦은 값이다. 결과의 `dataAsOf` 에 그대로 옮긴다. 자료가 하나도 없으면 맥락을 읽은 시각 |
| `home.sales` | 오늘(진행 중)과 **지난주 같은 요일 하루 전체**의 매출 · 주문 건수 · 증감 (동시간대 비교가 아니다. 영업 중 증감률만으로 좋다 · 나쁘다를 단정하지 않는다). 증감은 매출 쪽 계산 그대로. 증감 칸(`salesChange` · `orderCountChange`)의 이름 · 모양을 바꾸면 Python 증감 방향 검사도 함께 고친다 ([매출 분석 계약](../sales-analysis/README.md)의 맥락 절) |
| `home.inventory` | 재고 기록 확인 · 발주 검토 대상 (`SHORTAGE` → `CHECK_NEEDED` → `NOT_INITIALIZED` 순, 최대 10개). 전체 수는 `checkCount`. `estimatedQty` 는 추정이다 |
| `home.receiving` | 입고가 끝나지 않은 발주 (최근 순 최대 10개, 전체 수 `openCount`). `expectedArrival` 을 실제 도착일로 단정하지 않는다 |
| `home.weather` · `home.upcomingHolidays` | 프롬프트 참고용 (예보 · `businessDate` 부터 7일 안 공휴일). 매출 원인으로 단정하지 않는다. `mock: true` 면 목업 자료 |
| `pendingSuggestions[]` | 이 매장의 결정 대기(`PENDING` · `NEEDS_FIX`) 발주 · 쿠폰 · 메뉴 제안, 사장님 제안 목록 순서로 최대 20개. 결과의 `suggestionId` 는 이 번호만 쓴다 |

## 결과 `result.request.json`

| 칸 | 뜻 · 규칙 |
|---|---|
| `dataAsOf` | 맥락 `home.dataAsOf` 그대로. 저장 때 지금 값과 대조하지 않는다 (조회에서 `stale` 로 보인다) |
| `businessDate` | 작업 입력과 같아야 한다 (다르면 400) |
| `summary[]` | 오늘의 요약 1 ~ 3줄, 줄마다 1 ~ 100자 |
| `tasks[]` | 처리할 일 최대 5개. `type` · `urgency` · `title` (1 ~ 100자) · `reason` (1 ~ 300자) · `suggestionId` |
| `tasks[].type` | `PURCHASE` · `COUPON` · `MENU` (제안을 가리킬 수 있다) · `RECEIVING` 입고 확인 · `INVENTORY` 재고 기록 확인 · `REVIEW` 자료 확인 · 보완 (항상 `suggestionId: null`) |
| `tasks[].urgency` | `URGENT` 오늘 처리할 일 · `NORMAL`. 화면은 `URGENT` 를 먼저 보여 준다 (조회가 정렬한다) |
| `tasks[].suggestionId` | 맥락으로 받은 같은 유형의 제안 번호. 새 제안이 필요하면 `null` (분석은 제안을 만들지 않는다) |
| `conflicts[]` | 제안 충돌 최대 5개. `kind` · `suggestionId` (필수) · `relatedSuggestionId` · `reason` (1 ~ 300자) |
| `conflicts[].kind` | `STOCK_SHORTAGE` 부족 · 확인 대상 재료를 더 쓰는 제안 · `DUPLICATE` 목적 · 대상이 겹치는 두 제안 (`relatedSuggestionId` 에 다른 쪽) |
| `missing[]` | 맥락의 `home.missing` 을 그대로 옮긴다 (최대 20개). [아래 코드](#부족한-자료-코드-missing)가 아니면 400 |

- 개수 · 글자 수 한도는 홈 카드 크기에 맞춘 가정이다. 홈 화면 연결에서 바꿀 수 있다.
- 문장 속 숫자는 **맥락에 있는 값만** 쓴다. Python 이 저장 전에 검사한다. 절약 시간 · 판매처 비교 수 · 효과 수치를 만들지 않는다. 인과를 단정하지 않는다.
- **충돌 검증 담당**: Python 이 맥락(재고 확인 대상 · 결정 대기 제안)을 보고 충돌을 표시하고, Spring 은 가리킨 제안이 이 매장의 발주 · 쿠폰 · 메뉴 제안인지만 본다 (400). 충돌 표시는 **승인을 막지 않는다**. 쿠폰 승인 때의 재고 충돌 검사(`STOCK_CONFLICT`)는 쿠폰 쪽(#227) 일이다.
- Spring 검증: 작업이 운영 분석 · 진행 중 · `scope: HOME` 인지(409), 날짜(400), 제안 연결(400). **제안의 상태는 보지 않는다** (분석 도중 사장님이 결정할 수 있다). 조회가 지금 상태(`suggestionStatus`)를 함께 준다.
- 같은 작업이 다시 보내면 새로 저장하지 않고 **처음 저장한 결과**를 200 으로 돌려준다.

## 화면 조회 (`aiAnalysis`)

홈 브리핑 `aiAnalysis.data` (`AgentHomeAnalysisResponse`):

| 칸 | 뜻 |
|---|---|
| `result` | 가장 최근 완료 결과 (**오늘 것이 아닐 수 있다**). 없으면 `null`. `tasks[]` · `conflicts[]` 에 가리키는 제안의 지금 상태 `suggestionStatus` 가, `conflicts[]` 에는 상대 제안(`relatedSuggestionId`)의 지금 상태 `relatedSuggestionStatus` 도 붙는다 (가리키지 않거나 제안이 없으면 `null`) |
| `runningJob` | 오늘 진행 중 작업. 진행은 `GET …/agent/jobs/{jobId}` 로 본다 |
| `failedJob` | 오늘 마지막 작업이 실패(기한 초과 포함)했고 그 뒤 완료된 결과가 없으면 그 작업 (`errorCode`). AI 미설정 · 연결 실패도 여기로 보인다 |
| `stale` · `staleReason` | `DATE_PASSED` 오늘 결과가 아니다 (예: "어제 분석") · `DATA_CHANGED` 결과를 만든 뒤 매출 · 재고 · 발주 자료나 발주 · 쿠폰 · 메뉴 제안이 바뀌었다 (새 제안 · 수정 · 결정 포함. 지금 기준 시각 > `result.dataAsOf`, 기준은 맥락의 `home.dataAsOf` 와 같다). 화면은 "다시 분석"을 권한다. 자동으로 다시 시작하지 않는다 |

- 다시 분석해도 이전 결과는 지우지 않는다. 새 결과가 나오기 전까지(실패해도) 이전 결과를 준다.
- 조회가 실패하면 `aiAnalysis` 칸만 `available: false` (`HOME_AI_ANALYSIS_UNAVAILABLE`) 이고 홈의 다른 칸은 정상이다.
- 브리핑의 `suggestions` 는 결정 대기(`PENDING` · `NEEDS_FIX`) 제안 최대 5개다 (`GET …/agent/suggestions` 와 같은 모양 · 순서). 전체는 제안 목록에서 본다. `dataSummary` 는 여전히 서버 사실 요약(`SERVER_DATA`)이고 AI 결과와 섞지 않는다.

## 부족한 자료 코드 (`missing`)

Java 타입 `HomeAnalysisMissing`.

| 코드 | 뜻 |
|---|---|
| `SALES_UNAVAILABLE` | 매출을 읽지 못했다 → `sales: null` |
| `SALES_NOT_RECEIVED` | 오늘 판매 자료를 아직 받지 못했다 → 오늘 매출 · 건수 `null` |
| `COMPARE_SALES_NOT_RECEIVED` | 지난주 같은 요일 판매 자료가 없다 → 비교 값 · 증감 `null` |
| `INVENTORY_UNAVAILABLE` | 재고를 읽지 못했다 → `inventory: null` |
| `INVENTORY_NOT_INITIALIZED` | 초기 재고가 없는 품목이 있다 → 그 품목의 추정 재고 `null` |
| `RECEIVING_UNAVAILABLE` | 미입고 발주를 읽지 못했다 → `receiving: null` |
| `WEATHER_UNAVAILABLE` | 날씨를 읽지 못했다 (주소 미설정 포함) → `weather: null` |
| `HOLIDAY_UNAVAILABLE` | 공휴일을 읽지 못했다 → `upcomingHolidays: null` |

## 자료 기준 시각이 반영하지 못하는 것

`dataAsOf` 는 매출 쪽 기준 시각(오늘 · 지난주 같은 요일 판매, 매장 비용 변경 포함) · 사용 중인 재고 품목의 마지막 장부 변동 · 기준점 시각 · 미입고 발주의 생성 · 주문 시각 · 매장 발주 · 발주 줄의 마지막 변경 시각(취소 · 줄 정리처럼 미입고 목록에서 빠지는 변경 포함, #412) · 발주 · 쿠폰 · 메뉴 제안의 마지막 생성 · 변경 시각(새 제안 · 새 버전 · 보완 필요 · 승인 · 보류 · 반려 포함, 상태로 거르지 않는다, #369) 중 가장 늦은 값이다. 아래는 `stale` 을 켜지 않는다.

- 재고 운영 기준만 바뀐 것, 날씨 · 공휴일
- 원천들의 변경 시각을 최댓값 하나로 합치므로, 맥락을 읽는 동안 커밋된 변경이 다른 원천의 더 늦은 시각보다 이른 `updated_at` 을 가지면 놓칠 수 있다 (시각은 커밋 순서를 보장하지 않는다). 원천별 기준 시각 · 버전 번호 방식은 결과 계약(`dataAsOf` 한 칸)과 표 구조를 바꿔야 해서 지금 범위 밖이다
