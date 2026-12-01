# 쿠폰 제안 내부 API 계약 예시 (#41 · #168)

Python AI 워커 ↔ Spring 이 쿠폰 제안(`COUPON_SUGGEST`)에서 주고받는 JSON 예시입니다. Python 쪽(#168)이 초안을 올리고 Spring 쪽(#150 · #151)이 리뷰한 내용(#175)을 반영했습니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, Java · Python 계약 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/coupon-context` 응답 | Spring 이 정한다 (#150) |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/coupon-conditions/validate` 요청 (Python 이 실제로 보내는 모양) | Spring 이 정한다 (#150) |
| `validate.valid.response.json` | 위 API 응답 — 통과 | Spring 이 정한다 (#150) |
| `validate.invalid.response.json` | 위 API 응답 — 실패 (마진 미달 · 할인액 ≥ 판매가 · 원가 모름 · 예산 초과) | Spring 이 정한다 (#150) |

- 금액 · 수량: Spring 은 숫자로 내보내고, Python 은 Decimal 을 **문자열**(`"500"`)로 보냅니다. 양쪽 모두 둘 다 받습니다.
- 날짜(`validFrom` · `validTo` · `from` · `to`)는 한국 날짜 `YYYY-MM-DD`, 시간대(`start` · `end`)는 한국 시간 `HH:mm` 입니다 (설정 API 의 `CouponTimeRange` 와 같다). 요일은 `MON` ~ `SUN` 입니다.
- 작업 입력(`POST /jobs` 의 `input`)은 지금 빈 객체 `{}` 입니다. 재생성 입력(`baseSuggestionId` · 요청 문구)은 구현-2-7 이슈에서 더합니다.
- 첫 버전 범위 밖: 최소 주문 금액(`coupon.conditions` 의 "최소 주문"), 1인당 사용 한도 (POS 가 손님을 구분하는지 확인 전).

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
| `salesPeriod` | `recentSalesQty` 를 센 기간 (어제까지 최근 28일) |
| `menus` | 판매 중인 기본 메뉴. 제외 메뉴(`excludedMenuIds`)도 넣는다 (AI 가 고르지 않게 알려 주려고) |
| `menus[].unitCost` | 메뉴 1개의 현재 원가. 확인되지 않았으면 `null` (0 이 아니다) |
| `menus[].maxUnitDiscount` | 메뉴 1개당 할인할 수 있는 최대 금액 = (`price` − `unitCost`) × 50%, 원 미만 버림. 원가를 모르면 `null`. 50% 는 Spring 상수 한 곳에만 둔다 (`LOW_MARGIN` 기준) |
| `menus[].recentSalesQty` | `salesPeriod` 동안의 판매 수량. 받지 못했으면 `null` (판매 0 과 다르다) |
| `salesByHour` | `salesPeriod` 동안 한국 시간 0 ~ 23시별 `{ hour, orders, salesAmount }` 24줄. 매출 시간대 집계(`SalesSummaryService`)와 같은 기준. 판매를 받지 못했으면 `null` (0 과 구분) |
| `salesByWeekday` | 같은 기간 요일별 `{ dayOfWeek, orders, salesAmount }` 7줄 (`MON` ~ `SUN`). 받지 못했으면 `null` |
| `activeCoupons` | 기간 충돌을 피하는 데 쓰는 쿠폰. 승인된 쿠폰(`coupon` 행) 중 `validTo` ≥ 오늘이고 `pos_sync_status` 가 `PENDING` · `SYNCED` · `CHECKING` 인 것. 승인 대기 제안은 넣지 않는다 (동시 승인은 승인 API 가 다시 검증한다) |
| `budget` | **이번 달**(`month`) 예산 사용액 · 남은 금액. 월 예산이 없으면 둘 다 `null`. 검증은 후보의 `validFrom` 달 기준이라 이 달과 다를 수 있다 |
| `precheck` | 사전 점검 결과. `ok: false` 면 `issues` 가 하나 이상이다 |
| `baseSuggestion` | 재생성 작업일 때 이전 제안 `{ suggestionId, version, status, payload, evidence }`. 아니면 `null` |

- 재고 수량은 넣지 않는다. 품목별 현재 재고 조회(#173)가 머지되면 맥락에 넣고 `STOCK_CONFLICT` 를 정의한다.

사전 점검 코드 (`precheck.issues[].code`)

| 코드 | 뜻 |
|---|---|
| `NO_COUPON_SETTINGS` | 운영 설정이 없거나(`configured: false`), 저장은 됐지만 `goal` · `monthlyBudget` 이 `null` (예전 값이라 읽지 못함). 목표 · 월 예산을 다시 저장하도록 안내한다 |
| `COST_UNKNOWN` | 원가가 확인된 메뉴가 하나도 없음 |
| `NO_SALES_DATA` | 최근 판매를 받지 못함 |

- 사전 점검은 **어떤 후보도 만들 수 없는 경우**만 막는다. 예산은 사전 점검에서 보지 않고 검증의 `OVER_BUDGET`(후보 `validFrom` 달 기준)이 맡는다 (이번 달 예산이 바닥나도 다음 달 쿠폰은 만들 수 있게).

## 검증 `validate.*.json`

요청 (AI 가 만든 조건 후보)

| 키 | 뜻 |
|---|---|
| `name` | 쿠폰 이름 (1 ~ 100자, `coupon.name`) |
| `goal` | 이 쿠폰의 목적. 보통 `couponSettings.goal` 과 같다. 달라도 Spring 은 거절하지 않고 그대로 저장한다 (차순위 목적 검토 자리) |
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
| `calculated.maxDiscountAmount` | 쿠폰 1번 사용 = 메뉴 1개 할인. `min(issueQty, usageLimitQty)` × 메뉴별 `discountAmount` 중 가장 큰 값 (`usageLimitQty` 가 `null` 이면 `issueQty`) |
| `calculated.budgetRemainingAfter` | 후보 `validFrom` 이 속한 달의 남은 예산 − `maxDiscountAmount`. 넘으면 음수, 월 예산이 없으면 `null` |

- **400 은 JSON 형식 · 타입 오류만**이다. 기간 역순 · 메뉴 중복 · 요일 중복 · 할인율 범위 · 정액 소수는 Python 모델이 먼저 막는다. 그 밖에 내용이 틀린 것은 모두 `issues` 로 준다 (AI 가 고칠 수 있게).
- **숫자는 모두 Spring 이 계산한다.** AI 는 `calculated` 의 값을 만들거나 고치지 않는다.

실패 코드 (`issues[].code`)

| 코드 | 뜻 | 기준 |
|---|---|---|
| `UNKNOWN_MENU` | 맥락 `menus` 에 없는 메뉴 번호 | 옵션 메뉴 · 다른 매장 · 판매 중지 메뉴 포함 |
| `PAST_PERIOD` | `validFrom` 이 오늘(한국 날짜)보다 이전 | |
| `DISCOUNT_EXCEEDS_PRICE` | 할인 뒤 가격이 0 이하 | 그 메뉴의 `couponPrice` · `marginRate` 는 `null` |
| `OVER_BUDGET` | 최대 할인 부담이 남은 예산을 넘음 | 예산 사용액 = 승인된 쿠폰의 `maxDiscountAmount` 합계. 쿠폰은 `validFrom` 이 속한 달에 전액 잡는다 (실제 사용 내역 `coupon_redemption` 수집 전까지) |
| `LOW_MARGIN` | 할인액(`discountAmount`)이 그 메뉴의 `maxUnitDiscount` 를 넘음 | 메뉴마다 원가 구조가 달라 메뉴 1개 이익의 50% 를 기준으로 한다. 원가보다 싸게 파는 경우도 여기에 걸린다. `marginRate` 는 참고로만 준다 |
| `PERIOD_CONFLICT` | `activeCoupons` 와 **같은 메뉴 + 날짜 + 요일 + 시간대가 모두 겹침** | 빈 목록은 매일(`daysOfWeek`) · 종일(`timeRanges`) · 매장 전체 메뉴(`menuIds`)로 본다. 평일 오후 쿠폰과 주말 오전 쿠폰은 겹치지 않는다 |
| `EXCLUDED_MENU` | 제외 메뉴가 들어 있음 | `couponSettings.excludedMenuIds` |
| `EXCLUDED_TIME` | 제외 시간대와 겹침 | `couponSettings.excludedHours` |
| `STOCK_CONFLICT` | 재고가 부족한 재료를 더 쓰게 됨 | **미정**: #173 머지 뒤 정한다. 그전까지 오지 않는다 |
| `COST_UNKNOWN` | 원가를 몰라 손익을 계산할 수 없음 | 임의 값으로 채우지 않는다 |

- Python 은 모르는 코드가 와도 멈추지 않고 `message` 를 그대로 수정 요청에 쓴다.

## 제안 저장 (기존 `suggestions` API, #151)

`suggestionType: COUPON`, 제목은 쿠폰 이름이다. 검증 실패 보류(`NEEDS_FIX`, `stage: VALIDATION`)도 무엇이 보류됐는지 알 수 있게 쿠폰 이름을 쓰고, 조건이 없는 사전 점검 보류(`stage: PRECHECK`)만 `쿠폰 제안 보류` 다. 요청에 선택 칸 `status`(`PENDING` 기본 · `NEEDS_FIX`)를 더한다.

| | `payload` | `evidence.stage` | `evidence.issues` | `evidence.validation` | `evidence.revisions` |
|---|---|---|---|---|---|
| `PENDING` | 통과한 조건 (`validate` 요청 모양) | `null` | `[]` | 마지막 `validate` 응답 | 고친 횟수 |
| `NEEDS_FIX` (검증 실패) | 마지막 조건 (`validate` 요청 모양) | `VALIDATION` | 마지막 응답의 `issues` | 마지막 `validate` 응답 | 고친 횟수 |
| `NEEDS_FIX` (사전 점검) | `{}` | `PRECHECK` | `precheck.issues` | `null` | 0 |

- `evidence.issues` 가 화면의 보류 사유 · 보완 항목이다. `code` 와 `message` 는 Spring 이 준 값 그대로다.
- 예시 JSON(`suggestion.*.request.json`)은 #151 에서 `status` 칸이 정해지면 추가한다.
