# 신메뉴 추천 내부 API 계약 예시 (#133 · #132)

Python AI 워커 ↔ Spring 이 신메뉴 추천(`NEW_MENU_SUGGEST`)에서 주고받는 JSON 예시입니다. Java(`NewMenuContractTest`)와 Python(`ai/tests/test_new_menu_contracts.py`)이 이 파일로 모양을 검증합니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `job.input.json` | Spring → Python `POST /jobs` 의 `input` (`ai_job.request_params`) | `Map` (`focus` · `direction` · `menuGroup` · `itemIds` · `keyword`) |
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/menu-suggest-context` 응답 | `MenuSuggestContextResponse` |
| `trends.request.json` | `POST /internal/ai-jobs/{jobId}/trends` 요청 | `MenuSuggestTrendRequest` |
| `trends.response.json` | 위 API 응답 — 조회됨 | `MenuSuggestTrendResponse` |
| `trends.unavailable.response.json` | 위 API 응답 — 조회 못 함 (미설정 · 외부 오류) | `MenuSuggestTrendResponse` |
| `suggestion.request.json` | 기존 `POST /internal/ai-jobs/{jobId}/suggestions` 요청 (신메뉴의 `payload` · `evidence` 모양) | `AgentSuggestionSaveRequest` |

## 흐름

1. 화면이 `POST /api/stores/{storeId}/menus/new-menu-suggestions` 로 작업을 시작한다. 작업 종류 `NEW_MENU_SUGGEST`, 업무 키 `new-menu:store:{storeId}` (매장당 진행 중 작업 하나).
2. Python 이 `menu-suggest-context` 로 매장 맥락을 읽는다. 사용 중 품목이 3개 미만이면 여기서 끝낸다 (아래 맥락 절).
3. AI 가 추천 전에 살펴볼 방향 검색어(최대 5개, 예: "뱅쇼")를 고르고, Python 이 정리해 `trends` 를 한 번 조회한다 (#182).
   - 방향(#481): `STOCK` 은 트렌드를 조회하지 않는다 (`keywords: []` · `trends: null`). `TREND` 는 고른 `keyword` 를 검색어 맨 앞에 둔다.
   - 검색어를 고르는 AI 호출이 형식 오류이고 사장님 조건 `focus` 가 있으면, 판단하지 못한 조건을 쓰지 않게 트렌드 · 초안 없이 `FAILED`(`GENERATION_FAILED`)로 끝낸다.
   - `focus` 가 없는데 검색어를 고르는 AI 호출이 형식 오류거나(`TREND` 는 고른 키워드만 조회한다), 정리 뒤 남는 검색어가 없거나, `trends` 호출이 실패하면(400 · 시간 초과 · 5xx) 작업을 실패시키지 않고 `keywords: []` · `trends: null` 로 계속한다. `available: false` 응답은 조회를 시도한 것이라 `keywords` 를 남긴다.
4. 트렌드 결과까지 보고 후보 1개 + 레시피 초안을 만들고, 기존 `recipe-drafts/validate` 로 검증 · 수정한다. 수정 때 트렌드를 다시 조회하지 않는다.
5. 기존 `suggestions` 로 `MENU` 제안 1개를 저장한다. **한 작업 = 후보 1개 = 제안 1개.**

## 작업 입력 `job.input.json`

화면이 고른 조건을 칸마다 따로 넘긴다 (UF-16 A). 칸은 항상 모두 오고, 해당 없는 칸은 `null` 이다.

| 키 | 뜻 |
|---|---|
| `focus` | 요청사항 (선택, 앞뒤 공백을 지운 1~100자). 없으면 `null` 이고 매장 자료로 추천한다. 자유 글이라 화면에서 이름 · 전화번호 같은 개인정보를 쓰지 않도록 안내한다 |
| `direction` | 추천 방향 `STOCK`(남은 재료 먼저 쓰기) · `TREND`(요즘 뜨는 메뉴). `null` 이면 `focus` 만 받는 이전 방식이다 |
| `menuGroup` | 메뉴 종류 `DRINK`(음료) · `FOOD`(푸드). `direction` 이 있으면 항상 값이 있다 |
| `itemIds` | `STOCK` 에서 고른 재료 번호 1~3개 (고른 순서). 시작할 때 이 매장의 사용 중 원재료이고 재고가 0 이하로 확인되지 않은 것이다. 그 밖에는 `null` |
| `keyword` | `TREND` 에서 고른 트렌드 키워드 (앞뒤 공백을 지운 1~20자, 선택). 그 밖에는 `null` |

- Spring 이 시작할 때 조건을 확인한다. 어기면 작업을 만들지 않고 400 이다 ([도메인 규칙 신메뉴 추천](../../docs/rules/domain.md#신메뉴-추천)).

## 맥락 `context.response.json`

- `items`: 레시피 초안 맥락과 같다. 사용 중 품목 · 관리 단위 · 현재 단가 (확인되지 않았으면 `unitCost` · `costSource` 가 `null`. 0 이 아니다).
  - `stock`: 지금 추정 재고 (관리 단위, 재고 화면의 추정 재고와 같은 값). 기준점(초기 재고 · 실사)이 없으면 `null` 이다 (0 이 아니다). 장부가 실제보다 많이 빠졌으면 음수일 수 있다. Python 은 LLM 입력(음수는 "재고 확인 필요", `null` 은 "재고 모름". #233)과 근거 `evidence.stock`(값 그대로. #365)에 쓴다.
- `menus`: 이 매장의 **모든 기본 메뉴**다. 판매 중지(`saleStatus: INACTIVE`) · 삭제(`deleted: true`) 메뉴도 넣는다 (같은 이름을 다시 추천하지 않게). `recipe` 는 지금 레시피 (없으면 빈 목록).
- `categories`: 이 매장의 **모든 메뉴 분류**와 `group`(`DRINK` 음료 · `FOOD` 푸드)이다. 메뉴가 없는 분류도 넣는다. 사장님이 고른 메뉴 종류(`menuGroup`)에 맞는 분류를 고를 때 쓴다 (#480 · #481). 이 칸이 없는 이전 응답은 빈 목록으로 읽는다.
- `sales`: 메뉴 분석(#116)으로 **어제까지 최근 28일**(`from` ~ `to`)과 바로 앞 28일을 비교한 인기 · 부진 메뉴 (각 최대 3개). 받은 날이 하나도 없으면 `sales` 자체가 `null` 이다.
  - `changeRate` 는 두 기간을 모두 받았을 때만 숫자이고, 아니면 `null` 이다. 판매 0 과 받지 못함은 다르다.
- `dataGaps`: 부족한 자료 코드. 추천을 멈추지 않고 안내 · 근거에만 쓴다.

| 코드 | 뜻 |
|---|---|
| `SALES_NOT_RECEIVED` | 최근 28일 판매를 하루도 받지 못함 (`sales: null`) |
| `SALES_PARTIAL` | 최근 또는 비교 28일 중 받지 못한 날이 있음 (증감률 · 인기 · 부진이 비어 있을 수 있음) |
| `MISSING_UNIT_COST` | 단가가 확인되지 않은 사용 중 품목이 있음 (원가 · 추천 판매가를 계산하지 못할 수 있음) |
| `STOCK_NOT_PROVIDED` | 재고를 아는 품목이 없음. 사용 중 품목의 `stock` 이 **모두** `null` 일 때만 온다 (#234). 일부만 `null` 이면 코드가 오지 않고, Python 이 그 품목만 "재고 모름" 으로 표시한다 |

- 사용 중 품목이 3개 미만이면 Python 이 AI 를 부르지 않고 `FAILED(INSUFFICIENT_DATA)` 로 끝낸다 (Spring 은 맥락을 그대로 준다).
- `STOCK_NOT_PROVIDED` 판정 규칙:
  - **음수 재고도 "제공됨"** 으로 본다 (코드를 보내지 않는다). 장부가 실제보다 많이 빠지면 음수일 수 있고, 그건 "모름" 이 아니라 "확인 필요" 다.
  - **사용 중 품목이 0개면 코드를 보낸다** (`allMatch` 는 빈 목록에서 `true`). 어차피 3개 미만이라 Python 이 `INSUFFICIENT_DATA` 로 끝낸다.
  - `MISSING_UNIT_COST` 와 기준이 다르다: 단가는 **하나라도** 없으면(`anyMatch`) 보내고, 재고는 **모두** 없을 때(`allMatch`) 만 보낸다. 단가가 없으면 원가 · 추천 판매가 계산이 막히지만, 재고는 Python 이 품목마다 따로 "재고 모름" 을 표시할 수 있기 때문이다.

## 트렌드 `trends.*.json`

- 요청 `keywords`: 1 ~ 5개, 각 1 ~ 100자, 서로 다른 값. 어기면 400.
- Spring 이 네이버 데이터랩을 부른다: **오늘 전의 가장 가까운 일요일에 끝나는 12주 · 주별**(`timeUnit: week`, 월 ~ 일), 키워드마다 한 묶음. 주 중간에서 자르지 않아 조각 주가 없다.
- `ratio` 는 0 ~ 100 **상대 검색 관심도**다. 검색 횟수 · 판매량이 아니다. 한 번에 조회한 키워드끼리만 비교할 수 있다.
- `mock: true` 면 목업 응답이다 (로컬 · 개발). 화면은 '예시 데이터'로 표시한다. 목업은 어떤 검색어든 첫 주만 100 이라 Python 은 트렌드 자료 없음으로 본다 ([ai.md 신메뉴 추천](../../docs/rules/ai.md#신메뉴-추천)).
- 조회하지 못하면 `available: false` 와 `reason`(`NOT_CONFIGURED` 키 미설정 · `UNAVAILABLE` 외부 오류 · 응답 이상)을 주고 `results` 는 빈 목록이다. **HTTP 는 200** 이다 (추천은 트렌드 없이 계속).

## 제안 저장 `suggestion.request.json`

`suggestionType: MENU`, `workflowKey: new-menu:store:{storeId}`, 제목 `신메뉴 추천: <메뉴 이름>`.

**`payload`** (AI 가 만든 것)

| 키 | 뜻 |
|---|---|
| `menuName` · `lines` · `description` | 레시피 초안과 같은 모양 (`lines` 는 `recipe-drafts/validate` 요청 줄과 같다) |
| `category` | 맥락 `menus` 의 분류 중 하나 (없으면 `null`) |
| `reason` | 추천 이유 글. 트렌드는 조회한 검색어만, 숫자 없이 방향만 쓴다 (예: "최근 '딸기라떼' 검색 관심이 오르는 중이에요"). 트렌드 자료가 없으면([ai.md 신메뉴 추천](../../docs/rules/ai.md#신메뉴-추천)의 "트렌드" 행) 트렌드를 쓰지 않는다 |
| `keywords` | 추천 **전에** 트렌드를 조회한 방향 검색어 (메뉴 이름과 다를 수 있다. AI 출력이 아니라 Python 이 붙인다). 조회하지 않았거나 호출이 실패했으면 빈 목록 |

- 판매가 · 원가 · 마진 칸은 넣지 않는다. **Spring 이 화면에 보여 줄 때 계산한다** (추천 판매가 = 원가 ÷ 매장의 목표 원가율, 100원 단위 반올림. 원가를 모르면 계산 불가).

**`evidence`** (숫자는 Python 이 맥락 · 검증 · 트렌드 응답 값을 그대로 옮긴다. AI 가 만들지 않는다)

| 키 | 뜻 |
|---|---|
| `valid` · `lines` · `reasons` · `totalCost` · `missingCosts` | 마지막 `recipe-drafts/validate` 응답 그대로 (#78 비교용이라 모양을 바꾸지 않는다) |
| `usedItems` | 레시피에 쓴 매장 품목 `[{ itemId, itemName }]` |
| `newItems` | 매장에 없는 새 재료 `[{ itemName, quantity, unit }]` (2개까지) |
| `sales` | 맥락의 `sales` 그대로 (없으면 `null`) |
| `stock` | 재고 근거 (#365): 레시피에 쓴 매장 품목의 추천 당시 재고 `[{ itemId, itemName, stock, unit }]`. `stock` · `unit` 은 맥락 `items[]` 값 그대로다 (모르면 `null`, 음수도 그대로). 재고를 아는 품목이 맥락에 하나도 없거나(`STOCK_NOT_PROVIDED`) 넣을 줄이 없으면 칸 전체가 `null` 이다 (빈 목록은 없다). 새 재료와 맥락에 없는 품목은 넣지 않는다. 이전에 저장한 제안은 `null` 이다. Spring 응답 · 화면은 아직 이 칸을 읽지 않는다. 보여 줄 때는 `null` 을 "재고 모름", 음수를 "재고 확인 필요"로 한다 (LLM 입력과 같은 규칙) |
| `trends` | `trends` 응답 그대로 (조회하지 않았으면 `null`) |
| `dataGaps` | 맥락의 `dataGaps` 그대로 |
| `baseDate` | 계절 판단에 쓴 한국 날짜 `YYYY-MM-DD` (#147 리뷰, 화면이 계절 근거로 보여 준다) |
| `focus` | 작업 입력의 `focus` 그대로 (없으면 `null`) |
| `direction` · `menuGroup` · `keyword` | 작업 입력 그대로 (없으면 `null`, #481). Spring 상세 · 목록이 읽는다 |
| `selectedItems` | 작업 입력 `itemIds` 를 맥락 품목 이름과 함께 `[{ itemId, itemName }]` (고른 순서). 맥락에 없는 번호는 `itemName: null`. 고르지 않았으면 빈 목록 |

- Spring 은 저장할 때 다시 확인한다 (마지막 안전장치, 어기면 400): 새 재료(`NEW_ITEM`)가 3개 이상, 매장 품목을 하나도 쓰지 않음, 기존 기본 메뉴(판매 중지 · 삭제 포함)와 이름이 같음 (띄어쓰기 · 영문 대소문자 무시), 작업 입력 `itemIds`(사장님이 고른 재료) 중 레시피에 없는 것이 있음 (#480. 검증 결과의 품목 번호로 본다).
- 유효한 후보를 만들지 못하면 제안을 저장하지 않고 작업을 `FAILED`(`VALIDATION_FAILED` · `GENERATION_FAILED` · `INSUFFICIENT_DATA` · `FOCUS_OFF_TOPIC` · `FOCUS_UNKNOWN_ITEM` · `SELECTED_ITEM_UNAVAILABLE` · `SELECTED_ITEMS_MISMATCH`)로 끝낸다. `SELECTED_ITEM_UNAVAILABLE` 은 작업 입력 `itemIds` 중 맥락 `items`(사용 중 품목)에 없는 것이 있을 때다 (시작 뒤 사용 중지 등, #481). AI 를 부르지 않고 끝낸다. `SELECTED_ITEMS_MISMATCH` 는 고른 재료를 모두 넣고 메뉴 종류에 맞는 실제 메뉴를 만들 수 없다고 AI 가 답했을 때다 (예: 음료에 식빵). `FOCUS_*` 는 사장님 조건(`focus`)을 쓸 수 없을 때다: 카페 메뉴와 관계없음(AI 규칙 · 출력을 바꾸려는 글, 관계없는 요청이 섞인 글, 조건이 있을 때 모델이 판단 · 첫 초안 작성을 거절한 경우 포함) · 핵심 재료를 알 수 없음 ([ai.md 신메뉴 추천](../../docs/rules/ai.md#신메뉴-추천)). 안내 문구는 화면이 실패 코드로 정한다.
