# 쿠폰 제안 내부 API 계약 예시 (#41 · #168) — 초안

Python AI 워커 ↔ Spring 이 쿠폰 제안(`COUPON_SUGGEST`)에서 주고받는 JSON 예시입니다. **Python 쪽(#168)이 먼저 올린 초안이고, Spring 쪽(#150 · #151)이 리뷰해서 칸 이름 · 타입을 맞춥니다.**
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, Java · Python 계약 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/coupon-context` 응답 | Spring 이 정한다 (#150) |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/coupon-conditions/validate` 요청 (Python 이 실제로 보내는 모양) | Spring 이 정한다 (#150) |
| `validate.valid.response.json` | 위 API 응답 — 통과 | Spring 이 정한다 (#150) |
| `validate.invalid.response.json` | 위 API 응답 — 실패 (원가 모름 포함) | Spring 이 정한다 (#150) |

- 금액 · 수량: Spring 은 숫자로 내보내고, Python 은 Decimal 을 **문자열**(`"500"`)로 보냅니다. 양쪽 모두 둘 다 받습니다.
- 날짜(`validFrom` · `validTo` · `from` · `to`)는 한국 날짜 `YYYY-MM-DD`, 시간대(`start` · `end`)는 한국 시간 `HH:mm` 입니다 (설정 API 의 `CouponTimeRange` 와 같다).
- 작업 입력(`POST /jobs` 의 `input`)은 지금 빈 객체 `{}` 입니다. 재생성 입력(`baseSuggestionId` · 요청 문구)은 구현-2-7 이슈에서 더합니다.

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
| `menus[].recentSalesQty` | `salesPeriod` 동안의 판매 수량. 받지 못했으면 `null` (판매 0 과 다르다) |
| `activeCoupons` | 진행 중 · 예정 쿠폰. 기간 충돌을 피하는 데 쓴다 |
| `budget` | 이번 달(`month`) 예산 사용액 · 남은 금액. 월 예산이 없으면 둘 다 `null` |
| `precheck` | 사전 점검 결과. `ok: false` 면 `issues` 가 하나 이상이다 |
| `baseSuggestion` | 재생성 작업일 때 이전 제안 `{ suggestionId, version, status, payload, evidence }`. 아니면 `null` |

- 재고 수량은 넣지 않는다 (재고 쪽에 현재 재고량 계약 메서드가 아직 없다, #150 댓글).

사전 점검 코드 (`precheck.issues[].code`)

| 코드 | 뜻 |
|---|---|
| `NO_COUPON_SETTINGS` | 운영 설정을 저장한 적이 없음 |
| `COST_UNKNOWN` | 원가가 확인된 메뉴가 하나도 없음 |
| `NO_SALES_DATA` | 최근 판매를 받지 못함 |
| `BUDGET_EXHAUSTED` | 이번 달 남은 예산이 없음 |

## 검증 `validate.*.json`

요청 (AI 가 만든 조건 후보)

| 키 | 뜻 |
|---|---|
| `name` | 쿠폰 이름 (1 ~ 100자, `coupon.name`) |
| `goal` | 이 쿠폰의 목적. `couponSettings.goal` 과 같은 값 |
| `menuIds` | 적용 메뉴 (1개 이상, 맥락 `menus` 의 번호) |
| `discountType` · `discountValue` | `AMOUNT` 면 메뉴 1개당 할인액(원), `RATE` 면 할인율(%, 1 ~ 100) |
| `validFrom` · `validTo` | 운영 기간 (둘 다 포함) |
| `timeRanges` | 쓸 수 있는 시간대. 빈 목록이면 하루 종일 |
| `issueQty` | 발행 수량 (1 이상) |
| `usageLimitPerCustomer` | 1인당 사용 횟수 (없으면 `null`) |
| `reason` | 추천 근거 글. Spring 은 검증에 쓰지 않는다 |

응답

| 키 | 뜻 |
|---|---|
| `valid` | `issues` 가 비어 있으면 `true` |
| `issues` | 실패 항목 `[{ code, menuId, message }]`. 메뉴와 무관한 항목은 `menuId: null`. `message` 는 사장님에게 보여 줄 수 있는 문장 |
| `calculated.menus` | 요청 `menuIds` 와 같은 순서 · 같은 개수. `couponPrice` = `price` − `discountAmount` |
| `calculated.menus[].marginRate` | (`couponPrice` − `unitCost`) ÷ `couponPrice` × 100, 소수 첫째 자리. 원가를 모르면 `unitCost` · `marginRate` 가 `null` |
| `calculated.maxDiscountAmount` | 발행 수량이 모두 쓰였을 때의 최대 할인 부담 |
| `calculated.budgetRemainingAfter` | 남은 예산 − 최대 할인 부담. 넘으면 음수 |

- 요청 모양이 틀리면(없는 메뉴 번호, 기간 역순 등) 검증 결과가 아니라 400 이다.
- **숫자는 모두 Spring 이 계산한다.** AI 는 `calculated` 의 값을 만들거나 고치지 않는다.

실패 코드 (`issues[].code`)

| 코드 | 뜻 | 기준 |
|---|---|---|
| `OVER_BUDGET` | 최대 할인 부담이 남은 예산을 넘음 | **미정**: "이번 달 예산 사용액"의 정의 (#150 댓글 1) |
| `LOW_MARGIN` | 할인 뒤 마진이 기준보다 낮음 | **미정**: 마진 기준선 (#150 댓글 1) |
| `PERIOD_CONFLICT` | 진행 중 · 예정 쿠폰과 기간이 겹침 | 같은 메뉴만 볼지는 #150 에서 정한다 |
| `EXCLUDED_MENU` | 제외 메뉴가 들어 있음 | `couponSettings.excludedMenuIds` |
| `EXCLUDED_TIME` | 제외 시간대와 겹침 | `couponSettings.excludedHours` |
| `STOCK_CONFLICT` | 재고가 부족한 재료를 더 쓰게 됨 | **미정**: 재고 충돌의 정의 (#150 댓글 1). 정해질 때까지 오지 않는다 |
| `COST_UNKNOWN` | 원가를 몰라 손익을 계산할 수 없음 | 임의 값으로 채우지 않는다 |

- Python 은 모르는 코드가 와도 멈추지 않고 `message` 를 그대로 수정 요청에 쓴다.

## 제안 저장 (기존 `suggestions` API, #151)

`suggestionType: COUPON`, 제목은 쿠폰 이름(`NEEDS_FIX` · `PRECHECK` 는 `쿠폰 제안 보류`). 요청에 선택 칸 `status`(`PENDING` 기본 · `NEEDS_FIX`)를 더한다.

| | `payload` | `evidence.stage` | `evidence.issues` | `evidence.validation` | `evidence.revisions` |
|---|---|---|---|---|---|
| `PENDING` | 통과한 조건 (`validate` 요청 모양) | `null` | `[]` | 마지막 `validate` 응답 | 고친 횟수 |
| `NEEDS_FIX` (검증 실패) | 마지막 조건 (`validate` 요청 모양) | `VALIDATION` | 마지막 응답의 `issues` | 마지막 `validate` 응답 | 고친 횟수 |
| `NEEDS_FIX` (사전 점검) | `{}` | `PRECHECK` | `precheck.issues` | `null` | 0 |

- `evidence.issues` 가 화면의 보류 사유 · 보완 항목이다. `code` 와 `message` 는 Spring 이 준 값 그대로다.
- 예시 JSON(`suggestion.*.request.json`)은 #151 에서 `status` 칸이 정해지면 추가한다.
