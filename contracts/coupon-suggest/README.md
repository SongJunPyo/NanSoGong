# 쿠폰 제안 내부 API 계약 예시 (#41 · #168)

Python AI 워커 ↔ Spring 이 쿠폰 제안(`COUPON_SUGGEST`)에서 주고받는 JSON 예시입니다. Python 쪽(#168)이 초안을 올리고 Spring 쪽(#150 · #151)이 리뷰한 내용(#175)을 반영했습니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, Java(`CouponSuggestContractTest`) · Python 계약 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/coupon-context` 응답 | `CouponContextResponse` |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/coupon-conditions/validate` 요청 (Python 이 실제로 보내는 모양) | `CouponConditionRequest` |
| `validate.valid.response.json` | 위 API 응답 — 통과 | `CouponValidateResponse` |
| `suggestion.pending.request.json` · `suggestion.precheck.request.json` | `POST /internal/ai-jobs/{jobId}/suggestions` 요청 — 검증 통과 · 사전 점검 보류 (검증 실패 보류는 `stage: VALIDATION` 에 마지막 조건 · 응답) | `AgentSuggestionSaveRequest` |
| `validate.invalid.response.json` | 위 API 응답 — 실패 (마진 미달 · 할인액 ≥ 판매가 · 원가 모름 · 예산 초과) | `CouponValidateResponse` |
| `job.regenerate.input.json` | Spring → Python `POST /jobs` 의 `input` — 재생성 작업 (#195) | `CouponSuggestService.regenerate` 의 `Map` |
| `context.regenerate.response.json` | 재생성 작업의 `coupon-context` 응답 (`baseSuggestion` 만 다르다) | `CouponContextResponse` |

- 금액 · 수량: Spring 은 숫자로 내보내고, Python 은 Decimal 을 **문자열**(`"500"`)로 보냅니다. 양쪽 모두 둘 다 받습니다.
- 날짜(`validFrom` · `validTo` · `from` · `to`)는 한국 날짜 `YYYY-MM-DD`, 시간대(`start` · `end`)는 한국 시간 `HH:mm` 입니다 (설정 API 의 `CouponTimeRange` 와 같다). 요일은 `MON` ~ `SUN` 입니다.
- 작업 입력(`POST /jobs` 의 `input`)은 처음 추천이면 빈 객체 `{}`, 재생성(#195)이면 `{ baseSuggestionId, request }` 입니다 (`job.regenerate.input.json`). `request` 는 사장님이 바꾸고 싶은 점(1 ~ 300자)이고, 기준 제안 내용은 맥락의 `baseSuggestion` 으로 읽습니다. 두 칸은 함께 오거나 함께 빠집니다 (하나만 오면 Python 이 작업 입력 오류로 받지 않는다).
- 재생성 결과도 같은 저장 API 로 보냅니다. 부모 · `REGENERATE_REQUESTED` · `change_reason` 은 Spring 이 작업 행으로 채우므로 저장 요청에 넣지 않습니다.
- 첫 버전 범위 밖: 최소 주문 금액(`coupon.conditions` 의 "최소 주문"), 1인당 사용 한도 (POS 가 손님을 구분하는지 확인 전).

## 목표 (`goal`, #258)

목표 하나 = AI 가 **주로** 고르는 조건 칸 하나 = 근거 자료 하나입니다. 다른 칸을 막지는 않습니다 (예: `SLOW_HOURS` 인데 메뉴를 지정해도 된다).

| 코드 | 화면 이름 | AI 가 주로 고르는 칸 | 근거 자료 (맥락) |
|---|---|---|---|
| `SLOW_HOURS` | 한가한 시간대 매출 | `timeRanges` | `salesByHour` |
| `SLOW_DAYS` | 한가한 요일 매출 | `daysOfWeek` | `salesByWeekday` |
| `SLOW_MENUS` | 덜 팔리는 메뉴 판매 | `menuIds` | `menus[].recentSalesQty` |

- 재방문 · 신규 고객은 손님을 고르는 조건 칸 · 손님 단위 자료가 없어 뺐습니다. 자료가 생기면 다시 추가합니다.
- 예전 코드는 Flyway(`V202612021600`)가 옮겼습니다: `OFF_PEAK_SALES` → `SLOW_HOURS`, `REVISIT` · `NEW_CUSTOMER` 설정은 비움(다시 고른다), 그 목표의 결정 전 제안은 만료.

## 흐름

1. Python 이 `coupon-context` 로 매장 맥락을 읽는다.
2. `precheck.ok` 가 `false` 면 AI 를 부르지 않고 `NEEDS_FIX` 제안을 저장한다.
3. AI 가 조건 후보를 만들고 `coupon-conditions/validate` 로 검증한다. 실패하면 `issues` 를 보고 고친다.
   - 고치는 횟수는 `min(couponSettings.readjustLimit, 2)` 까지다.
4. 통과하면 `PENDING`, 한도까지 고쳐도 실패하면 `NEEDS_FIX` 로 기존 `POST /internal/ai-jobs/{jobId}/suggestions` 에 저장한다 (`suggestionType: COUPON`). **한 작업 = 제안 1개.**

## 맥락 `context.response.json`

| 키 | 뜻 |
|---|---|
| `couponSettings` | 운영 설정. 칸 이름은 설정 API(`CouponSettingsResponse`, #149)와 같다. 저장한 적이 없으면 `configured: false` · `goal` · `monthlyBudget` 은 `null` · `readjustLimit` 은 2 |
| `salesPeriod` | `recentSalesQty` · `salesByHour` 를 센 기간 (어제까지 최근 28일). `receivedDays` 는 그 기간 중 판매를 받은 날 수 — 기간 일수보다 적으면 판매량이 일부 날짜 것이다 |
| `menus` | 판매 중인 기본 메뉴. 제외 메뉴(`excludedMenuIds`)도 넣는다 (AI 가 고르지 않게 알려 주려고) |
| `menus[].unitCost` | 메뉴 1개의 현재 원가. 확인되지 않았으면 `null` (0 이 아니다) |
| `menus[].maxUnitDiscount` | 1개당 할인할 수 있는 최대 금액 = (`price` − `unitCost`) × 50%, 원 미만 버림 (마진이 없으면 0). 원가를 모르면 `null`. 50% 는 Spring 상수(`MAX_DISCOUNT_SHARE_OF_MARGIN`) 한 곳에만 있다 |
| `menus[].recentSalesQty` | `salesPeriod` 동안의 판매 수량. 받지 못했으면 `null` (판매 0 과 다르다) |
| `salesByHour` | `salesPeriod` 동안 한국 시간 0 ~ 23시별 `{ hour, orders, salesAmount }` 24줄 (매출 보기 `groupBy=HOUR` 와 같은 기준). 판매를 받지 못했으면 `null` |
| `salesByWeekday` | `salesPeriod` 동안 요일별 `{ dayOfWeek, orders, salesAmount, days, averageOrders }` (`MON` → `SUN`, 받은 날만 더한 합. 28일이면 요일마다 4번). days는 받은 날 수, averageOrders는 주문 수 ÷ days를 소수 둘째 자리 반올림(HALF_UP)한 하루 평균이다. 요일 비교는 합계가 아니라 이 평균을 쓴다. 그 기간에 받은 날이 없는 요일은 줄이 없다. 판매를 받지 못했으면 `null` (#258) |
| `activeCoupons` | 기간 충돌을 피하는 데 쓰는 쿠폰. 승인된 쿠폰(`coupon` 행) 중 `validTo` ≥ 오늘이고 `pos_sync_status` 가 `PENDING` · `SYNCED` · `CHECKING` 인 것. 승인 대기 제안은 넣지 않는다 (동시 승인은 승인 API 가 다시 검증한다). `menuIds` 가 **`null` 이면 대상 불명**(예전 쿠폰이 "음료 전체"처럼 글로만 적음 → 충돌 판단에서 뺀다), 빈 목록이면 매장 전체 메뉴. `daysOfWeek` 가 빈 목록이면 매일, `timeRanges` 가 빈 목록이면 하루 종일 |
| `budget` | **이번 달**(`month`) 예산 사용액 · 남은 금액. 월 예산이 없거나, 할인 부담을 계산할 수 없는 쿠폰이 있으면 둘 다 `null`. 검증은 후보의 `validFrom` 달 기준이라 이 달과 다를 수 있다 |
| `precheck` | 사전 점검 결과. `ok: false` 면 `issues` 가 하나 이상이다 |
| `baseSuggestion` | 재생성 작업일 때 이전 제안 `{ suggestionId, version, status, payload, evidence }`. 아니면 `null`. `payload` 는 그때의 조건(사전 점검 보류였으면 빈 객체), `evidence` 는 그때의 `stage` · `issues` · `validation` |

- 재고 수량 · 재료 재고 상태는 넣지 않는다. 재고 충돌은 검증의 `STOCK_CONFLICT` 로만 알린다.

사전 점검 코드 (`precheck.issues[].code`)

| 코드 | 뜻 |
|---|---|
| `NO_COUPON_SETTINGS` | 운영 설정이 없거나(`configured: false`), 저장은 됐지만 `goal` · `monthlyBudget` 이 `null` (예전 값이라 읽지 못함). 목표 · 월 예산을 다시 저장하도록 안내한다 |
| `COST_UNKNOWN` | 원가가 확인된 메뉴가 하나도 없음 (제외 메뉴 빼고) |
| `NO_DISCOUNTABLE_MENU` | 원가는 확인됐지만 할인 상한(`maxUnitDiscount`)이 0 보다 큰 메뉴가 하나도 없음 (제외 메뉴 빼고). 판매가 · 단가를 확인하도록 안내한다 |
| `NO_SALES_DATA` | 최근 판매를 받지 못함 |

- 사전 점검은 **어떤 후보도 만들 수 없는 경우**만 막는다. 예산은 사전 점검에서 보지 않고 검증의 `OVER_BUDGET`(후보 `validFrom` 달 기준)이 맡는다 (이번 달 예산이 바닥나도 다음 달 쿠폰은 만들 수 있게).

## 검증 `validate.*.json`

요청 (AI 가 만든 조건 후보)

| 키 | 뜻 |
|---|---|
| `name` | 쿠폰 이름 (1 ~ 100자, `coupon.name`) |
| `goal` | 이 쿠폰의 목적 (`SLOW_HOURS` · `SLOW_DAYS` · `SLOW_MENUS`, 아래 목표 표). 보통 `couponSettings.goal` 과 같다. 달라도 Spring 은 거절하지 않고 그대로 저장한다 (사장님 재생성 요청으로 목표가 바뀔 수 있다. AI 가 스스로 목표를 바꾸지는 않는다, #250) |
| `menuIds` | 적용 메뉴 (1개 이상, 서로 다른 번호, 맥락 `menus` 의 번호) |
| `discountType` · `discountValue` | `AMOUNT` 면 메뉴 1개당 할인액(원, 정수), `RATE` 면 할인율(%, 1 ~ 99) |
| `validFrom` · `validTo` | 운영 기간 (둘 다 포함) |
| `timeRanges` | 쓸 수 있는 시간대. 빈 목록이면 하루 종일 |
| `daysOfWeek` | 쓸 수 있는 요일 (서로 다른 값). 빈 목록이면 매일 |
| `issueQty` | 발행 수량 (1 이상) |
| `usageLimitQty` | 전체 사용 한도 (1 이상). 발행 수량까지 쓸 수 있으면 `null` |
| `reason` | 추천 근거 글. Spring 은 검증에 쓰지 않는다 |

응답

| 키 | 뜻 |
|---|---|
| `valid` | `issues` 가 비어 있으면 `true` |
| `issues` | 실패 항목 `[{ code, menuId, message }]`. 메뉴와 무관한 항목은 `menuId: null`. `message` 는 사장님에게 보여 줄 수 있는 문장 |
| `calculated.menus` | 요청 `menuIds` 순서. 맥락에 없는 메뉴(`UNKNOWN_MENU`)는 빠진다. Python 은 순서가 아니라 `menuId` 로 짝을 찾는다 |
| `calculated.menus[].discountAmount` | 메뉴 1개 할인액. `AMOUNT` 는 `discountValue` 그대로, `RATE` 는 `price` × 할인율 ÷ 100 을 **원 미만 버림** (예: 3,500원 × 13% = 455원). 옵션 가격은 할인 대상이 아니라 기본 메뉴 `price` 기준이다 |
| `calculated.menus[].couponPrice` | `price` − `discountAmount`. 0 이하면 `null` (`DISCOUNT_EXCEEDS_PRICE`) |
| `calculated.menus[].marginRate` | (`couponPrice` − `unitCost`) ÷ `couponPrice` × 100, 소수 첫째 자리 **반올림(HALF_UP)** (예: 66.25 → 66.3). 원가를 모르거나 `couponPrice` 가 `null` 이면 `null` |
| `calculated.maxDiscountAmount` | 쿠폰 1번 사용 = 메뉴 1개 할인. `min(issueQty, usageLimitQty)` × 메뉴별 실제 할인액(`min(discountAmount, price)`) 중 가장 큰 값 (`usageLimitQty` 가 `null` 이면 `issueQty`) |
| `calculated.budgetRemainingAfter` | 후보 `validFrom` 이 속한 달의 남은 예산 − `maxDiscountAmount`. 넘으면 음수. 월 예산이 없거나 그 달 예산 사용액을 계산할 수 없으면 `null` |

- **400 은 형식 오류만**이다: JSON · 타입 오류와, Python 모델이 먼저 막는 기간 역순 · 시간 역순 · 메뉴 중복 · 요일 중복 · 할인율 1 ~ 99 밖 · 정액 소수. 그 밖에 내용이 틀린 것은 모두 `issues` 로 준다 (AI 가 고칠 수 있게).
- **숫자는 모두 Spring 이 계산한다.** AI 는 `calculated` 의 값을 만들거나 고치지 않는다.

실패 코드 (`issues[].code`)

| 코드 | 뜻 | 기준 |
|---|---|---|
| `UNKNOWN_MENU` | 맥락 `menus` 에 없는 메뉴 번호 | 옵션 메뉴 · 다른 매장 · 판매 중지 메뉴 포함 |
| `PAST_PERIOD` | `validFrom` 이 오늘(한국 날짜)보다 이전 | |
| `DISCOUNT_EXCEEDS_PRICE` | 할인 뒤 가격이 0 이하 | 그 메뉴의 `couponPrice` · `marginRate` 는 `null` |
| `OVER_BUDGET` | 최대 할인 부담이 남은 예산을 넘음 | 예산 사용액 = 그 달에 **시작한** 승인 쿠폰의 최대 할인 부담 합계 (실제 사용 내역 `coupon_redemption` 수집 전까지). 쿠폰은 시작한 달에 전액 잡는다 — 지난달 시작해 이어지는 쿠폰은 지난달 예산이다 (달마다 나누지 않는다) |
| `BUDGET_UNKNOWN` | 그 달에 시작한 쿠폰 중 할인 부담을 계산할 수 없는 쿠폰이 있어 예산을 확인할 수 없음 | 쿠폰 부담 = `conditions.maxDiscountAmount`(숫자 · 숫자 글자), 없으면 1회 할인 × min(발행 수량, 사용 한도). 정률은 적용 메뉴 중 가장 비싼 메뉴 가격으로 추정(대상 불명이면 매장 메뉴 중). **수량 제한이 없거나 할인을 모르면 계산 불가** |
| `LOW_MARGIN` | 할인액(`discountAmount`)이 그 메뉴의 `maxUnitDiscount` 보다 큼 (원가보다 싸게 파는 경우 포함) | 메뉴마다 (판매가 − 원가) × 50%. 할인 뒤 가격이 0 이하면 `DISCOUNT_EXCEEDS_PRICE` 만 낸다 |
| `PERIOD_CONFLICT` | `activeCoupons` 와 **메뉴 · 날짜 · 요일 · 시간대가 모두 겹침** | 겹친 날짜 안에 두 쿠폰 모두 쓸 수 있는 요일이 있고, 시간대도 겹쳐야 한다 (빈 목록 = 매일 · 하루 종일). 대상 불명(`menuIds: null`) 쿠폰은 판단할 수 없어 보지 않는다 |
| `EXCLUDED_MENU` | 제외 메뉴가 들어 있음 | `couponSettings.excludedMenuIds` |
| `EXCLUDED_TIME` | 제외 시간대와 겹침 | `couponSettings.excludedHours` |
| `STOCK_CONFLICT` | 대상 메뉴의 레시피 재료 중 재고가 부족하거나 확인이 필요함 | 메뉴마다 (`menuId`). 재료 재고 상태가 `SHORTAGE`(0 이거나 발주 검토 기준 이하) · `CHECK_NEEDED`(추정 재고 음수)인 재료가 있으면 낸다. `SHORTAGE` 는 추정 재고 + 입고 예정으로 다시 판정해도 부족일 때만 낸다. 재고를 모르거나 기준이 없는 재료 · 레시피가 없는 메뉴는 판단하지 않는다. `message` 에 재료 이름(3개까지, 나머지는 "외 N개") |
| `COST_UNKNOWN` | 원가를 몰라 손익을 계산할 수 없음 | 임의 값으로 채우지 않는다 |
| `NO_COUPON_SETTINGS` | 운영 설정 · 목표 · 월 예산이 없음 | 사전 점검과 같은 기준. 검증에서도 내서 예산을 건너뛴 채 통과하지 않게 한다 |

- Python 은 모르는 코드가 와도 멈추지 않고 `message` 를 그대로 수정 요청에 쓴다.

## 제안 저장 (기존 `suggestions` API, #151)

`suggestionType: COUPON`, 제목은 쿠폰 이름(`NEEDS_FIX` · `PRECHECK` 는 `쿠폰 제안 보류`). 선택 칸 `status`(`PENDING` 기본 · `NEEDS_FIX`)를 보낸다. Spring 확인(#151):

- `status` 는 `PENDING` · `NEEDS_FIX` 만 (그 밖은 400). 보내지 않으면 `PENDING` (레시피 · 신메뉴 저장은 그대로)
- `NEEDS_FIX` 는 쿠폰 제안 작업만, `evidence.stage` 가 `PRECHECK` · `VALIDATION` 이어야 하고, `PRECHECK` 면 `payload` 가 `{}` 여야 한다 (아니면 400)
- `NEEDS_FIX` 제안은 승인할 수 없다 (승인 API, 구현-2-8)
- 새 추천의 업무 키는 `coupon:store:{storeId}:{AI 가 새로 만든 가장 최근 쿠폰 제안 번호, 없으면 0}` 이다 (그 제안이 사전 점검 보류면 그 업무 키). 재생성은 기준 제안의 업무 키를 쓴다. Spring 이 작업을 만들 때 정하고, Python 은 작업의 `workflowKey` 를 그대로 보낸다

| | `payload` | `evidence.stage` | `evidence.issues` | `evidence.validation` | `evidence.revisions` |
|---|---|---|---|---|---|
| `PENDING` | 통과한 조건 (`validate` 요청 모양) | `null` | `[]` | 마지막 `validate` 응답 | 고친 횟수 |
| `NEEDS_FIX` (검증 실패) | 마지막 조건 (`validate` 요청 모양) | `VALIDATION` | 마지막 응답의 `issues` | 마지막 `validate` 응답 | 고친 횟수 |
| `NEEDS_FIX` (사전 점검) | `{}` | `PRECHECK` | `precheck.issues` | `null` | 0 |

- `evidence.issues` 가 화면의 보류 사유 · 보완 항목이다. `code` 와 `message` 는 Spring 이 준 값 그대로다.
- 예시: `suggestion.pending.request.json` · `suggestion.precheck.request.json` (Java `CouponSuggestContractTest` 가 읽는다)
- 사장님이 직접 고친 버전(`OWNER_EDITED`, #194)도 `payload` 는 같은 조건 모양이고 `evidence` 는 `PENDING` 행과 같다. 다만 Spring 이 만든 값이라 금액이 문자열이 아니라 숫자(`"discountValue": 700`)다. 읽는 쪽은 둘 다 받는다


## 목표 코드 변경 배포

이 절은 `V202612021600__reclassify_coupon_goal.sql`로 목표를 바꾸는 배포에 적용한다. Spring과 Python API·워커는 같은 변경이 포함된 이미지로 교체한다. 구버전과 신버전을 섞어 서비스하지 않는다.

1. 신규 쿠폰 제안·재생성 요청을 유지보수로 차단한다. 기존 작업의 내부 조회·보고는 허용한다.
2. 기존 `COUPON_SUGGEST` 작업을 구버전 서비스로 끝낸다. Spring `ai_job`과 Python 등록부 양쪽에 대기·실행·재시도 작업이 남아 있으면 배포를 진행하지 않는다. 기존 작업을 확인 없이 삭제하거나 새 워커로 재개하지 않는다.
3. 기존 AI 워커를 정상 종료하고 Python API와 Spring을 중지한다. 구버전 워커가 종료된 것을 확인한 뒤 새 Spring을 시작해 Flyway를 적용한다. 그 다음 같은 변경의 Python API·워커를 시작한다.
4. 마이그레이션 후 재개 대상인 구버전 쿠폰 작업이 없는지 확인한다. 완료된 작업의 체크포인트는 보존하고 새 작업에서 재사용하지 않는다. 남아 있으면 신규 요청을 열지 않고 원인을 확인한다. 새 작업은 새 jobId로 시작한다.
5. 쿠폰 설정 조회와 가짜 모델을 사용한 제안 저장·승인 확인 후 신규 요청 차단을 해제한다. 자동 배포만으로 위 작업 정리가 보장된다고 가정하지 않는다.

옛 설정의 `OFF_PEAK_SALES`와 `한가한 시간대 매출`은 `SLOW_HOURS`, `평일 매출`은 `SLOW_DAYS`로 옮긴다. `REVISIT`·`NEW_CUSTOMER`는 목표를 비우므로 사용자가 다시 고른다. 결정 전 제안도 변환하거나 만료하고 수정 시각을 갱신한다. 승인된 조건 기록은 그대로 둔다. 이미 공용 DB에 적용된 마이그레이션은 수정하지 않는다 ([DB 규칙](../../docs/rules/db.md#표-만들기--바꾸기-flyway)).
