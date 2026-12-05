# 발주 제안 내부 API 계약 예시 (#39 · #162 P3)

Python AI 워커 ↔ Spring 이 발주 제안(`PURCHASE_SUGGEST`)에서 주고받는 JSON 예시입니다. Python 쪽(#39)과 Spring 쪽(#305)이 이 모양으로 맞췄습니다. 모양이 바뀌면 이 파일을 먼저 고칩니다. Spring 쪽 규칙은 [도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안)에 있습니다.
Python(`ai/tests/test_purchase_contracts.py`)과 Java(`PurchaseSuggestContractTest`)가 같은 파일로 모양을 검증합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

> 🚨 제안 단위가 거래처에서 **품목**으로 바뀝니다 (#452 · #457). 새 계약 초안은 [`item/`](item/README.md)에 있고, Spring(#463) · Python(#460) 구현과 함께 이 폴더의 예시를 바꿉니다. 그 전까지 이 문서가 지금 동작하는 계약입니다.

| 파일 | API | Python 타입 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/purchase-context` 응답 | `PurchaseContext` |
| `lookup.request.json` · `search.request.json` | `POST /internal/ai-jobs/{jobId}/purchase-lookups` 요청 — 상품 하나 조회 · 검색 | `ProductLookupRequest` · `ProductSearchRequest` |
| (응답) [`../executor/result.*.json`](../executor/README.md#결과) | 위 API 응답 = 실행기 결과 모양 그대로 | `LookupProductResult` · `SearchProductsResult` |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/purchase-plans/validate` 요청 (Python 이 실제로 보내는 모양) | `PurchasePlan` |
| `validate.valid.response.json` · `validate.invalid.response.json` | 위 API 응답 — 통과 · 실패 | `PurchaseValidation` |
| `suggestion.request.json` | `POST /internal/ai-jobs/{jobId}/suggestions` 요청 (`suggestionType: PURCHASE`) | `SuggestionSave` (payload = `PurchasePayload`) |

- 작업 입력(`POST /jobs` 의 `input`)은 빈 객체 `{}` 입니다. 거래처 · 품목은 Spring 이 작업 행에 두고 맥락으로 줍니다.
- 작업 결과: 제안을 저장하면 `SUCCEEDED` 입니다. 저장하지 못하면 `FAILED` 이고 발주 제안에서 나오는 실패 코드(`ai_job.error_code`)는 둘입니다 (모든 작업 공통 코드는 [ai/README](../../ai/README.md#작업-api-spring--python)). 검증을 통과하지 못하면 `VALIDATION_FAILED`, 조회가 멈췄거나(로그인 필요 · 조회 오류) 계획에 넣을 품목이 없으면 `GENERATION_FAILED` 입니다. 🚨 조회 중단과 넣을 품목 없음은 전용 코드가 없어 `ai_job` 만으로는 구분되지 않습니다 (Python 로그에만 남는다). 구분하려면 새 코드를 함께 정해야 합니다.
- 금액 · 수량: Spring 은 숫자로 내보내고, Python 은 Decimal 을 **문자열**(`"10000"`)로 보냅니다. 양쪽 모두 둘 다 받습니다. 단, 상품 조회에서 온 값(`unitPrice` · `shippingFee`)은 실행기 계약대로 원 단위 정수입니다.
- 날짜는 한국 날짜 `YYYY-MM-DD`(숫자는 날짜로 읽지 않는다), 시각은 오프셋이 있는 ISO 8601 입니다.

## 정한 것 (#162 정할 것 3 · #305)

| 항목 | 정한 것 | 이유 |
|---|---|---|
| 한 작업의 범위 | **거래처 하나 = 작업 하나 = 제안 하나** (= 승인 뒤 발주 하나). 여러 거래처 품목을 고르면 Spring 이 거래처별로 작업을 나눠 시작한다 | 승인 범위 · 실행 · 입고가 발주 단위다 |
| 업무 키 | 형식은 Spring 이 정한다. 같은 거래처에 하루 두 번 발주할 수 있어야 하므로 날짜만으로 만들지 않는다 (예시는 쿠폰처럼 마지막으로 결정된 제안 번호를 붙인 모양) | 승인된 버전이 있는 업무 키에는 새 버전을 승인할 수 없다 |
| 대상 거래처 | 주문 방식 `API` · `BROWSER` 만. `MANUAL`(단골 가게)은 작업을 만들지 않는다 (발주 필요 목록 + 직접 발주 등록으로) | 온라인으로 상품 · 가격을 확인할 방법이 없다 |
| 상품 확인 | Python 이 `purchase-lookups` 로 요청하고, **Spring 이 주문 방식에 맞게** 처리한다: `API` 는 거래처 서버 조회, `BROWSER` 는 실행기 `LOOKUP_PRODUCT` · `SEARCH_PRODUCTS`. 응답은 실행기 결과 모양으로 맞춘다. Spring 은 이 작업에서 처리한 조회 결과를 검증 때 대조할 수 있게 남긴다. 🚨 실행기 명령 전달 방식이 미정이라, 지금 `BROWSER` 는 Spring 이 목업 쇼핑몰을 임시로 직접 조회한다 ([도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안) 4) | 실행기 명령은 Spring 이 발급한다 ([실행기 계약](../executor/README.md#흐름)) |
| 대안 범위 | **주 거래처(작업 거래처) 안**에서 먼저 찾는다. 쓸 수 있는 대안이 없을 때만 사장님이 지정한 쇼핑몰에서 찾는다 (아래 미정 #422). 지정 쇼핑몰에서 고른 품목은 이 작업의 제안에 넣지 않는다 | 한 제안 = 한 거래처 |
| 계산 · 검사 | 필요량 · 주문 수량 · 금액 · 가격 기준 · 도착일 · 대체 허용 조건은 **Spring 이** `validate` 에서 다시 계산한다. 계획의 상품 값(가격 · 포장 · 판매자 · 옵션 · 도착일)도 Spring 이 처리한 조회 결과와 대조한다 | [AI 규칙 기본 원칙](../../docs/rules/ai.md#기본-원칙) 숫자는 서버가 |

### 미정

- **지정 쇼핑몰 대안 (#422)**: 대안을 사장님이 지정한 쇼핑몰(`BROWSER` 거래처)에서도 찾는다. 주 거래처 안에 쓸 수 있는 대안이 있으면 그것을 쓰고, 없을 때만 지정 쇼핑몰을 찾는다. Spring 이 맥락에 `alternativeSuppliers`(작업 거래처와 같은 모양, 작업 거래처는 빠짐)를 주고, 조회 · 검색 요청이 `supplierId`(없으면 작업 거래처)를 받기로 했다. Python 은 이 두 칸을 미리 받는다: 맥락에 없으면 빈 목록(지정 쇼핑몰 없음), 요청은 거래처를 정할 때만 `supplierId` 를 보낸다. 🚨 예시 JSON 은 Spring 구현과 **같은 PR** 에서 고친다 (Java 계약 테스트가 맥락을 다시 내보내 모양을 비교해서, 예시만 먼저 고치면 깨진다). 고르는 방법은 아래 [대안 후보를 고르는 방법](#대안-후보를-고르는-방법-python) 6. 🚨 다른 쇼핑몰에서 고른 품목을 Spring 에 넘기는 결과 · 대안 작업의 업무 키 · 맥락은 #422 에서 정한다. 그 전까지 그 품목은 이 작업의 근거(`evidence.checks` 의 `alternativeSupplierId`)에만 남는다. Spring 이 목록을 주기 전에는 목록이 비어 있어 지금 동작(주 거래처 안)과 같다.
- **주소(`productUrl`)만 있는 지정 상품을 조회하는 방법**: 실행기 `LOOKUP_PRODUCT` 는 `productId` 로만 조회한다. 주소 → 상품 코드 변환이나 조회 명령에 주소 칸을 더하는 방법을 정해야 한다. 정하기 전까지 Python 은 이런 품목을 **검색으로 바꿔 사지 않고** 계획에서 뺀다 (`checks.outcome` = `DESIGNATED_URL_ONLY`). Spring 도 이런 품목을 지정 상품으로 보고 `NO_DESIGNATED_PRODUCT` 대안을 받지 않는다. 지정 상품부터 확인한다는 규칙([도메인 규칙 발주 · 구매](../../docs/rules/domain.md#발주--구매) 2)을 지키기 위해서다.
- 🚨 **옵션 없는 `BROWSER` 상품의 주문**: 계획 줄의 `optionId` 는 상품에 옵션이 없으면 `null` 이다 (아래 [계획](#계획-validaterequestjson--제안-payload-의-바탕)). 지금 옵션이 없는 상품은 `API` 거래처에서만 나온다 (Spring 이 `options: []` 로 준다. 목업 쇼핑몰 상품은 모두 옵션이 있다). 실행기 `CREATE_CHECKOUT` 는 아직 옵션을 꼭 받으므로, 실제 쇼핑몰 상품에 옵션이 없을 때 주문을 어떻게 보낼지는 발주 실행(P5)에서 정한다.

## 흐름

1. Python 이 `purchase-context` 로 거래처 · 품목별 필요량 · 구매 설정을 읽는다.
2. 필요량(`needQty`)이 0 보다 큰 품목마다 지정 상품(`purchaseConfig.productRef`)을 `LOOKUP_PRODUCT` 로 확인한다. 지정 상품이 없으면 `searchKeyword`(없으면 품목명)로 `SEARCH_PRODUCTS` 한다.
3. 검색 결과(`ProductSummary`)에는 도착 예정일 · 포장 · 옵션이 없다. 고른 후보는 **`LOOKUP_PRODUCT` 로 다시 조회**하고, 계획에는 그 조회 결과의 값을 쓴다.
4. 계획을 `purchase-plans/validate` 로 검증한다. 지정 상품이 가격 기준 초과 · 도착 늦음으로 실패하면 그것도 확인된 사유다.
5. 사유가 **확인된** 품목만 같은 거래처에서 대안을 찾아(2 ~ 3 과 같은 방법) 다시 검증한다. 고르는 방법 · 횟수 한도는 아래 [대안 후보를 고르는 방법](#대안-후보를-고르는-방법-python) · [검증에서 떨어진 뒤](#검증에서-떨어진-뒤-python)에 있다.
6. 통과하면 `PENDING` 제안으로 저장한다. 통과하지 못한 계획은 저장하지 않는다 (승인할 수 없다).

### 상품 조회 결과를 Python 이 다루는 방법

| 결과 | 뜻 | 대안 탐색 |
|---|---|---|
| `SUCCEEDED` · `inStock: true` | 지정 상품 사용 가능 | 하지 않는다 (검증에서 가격 · 도착일로 떨어지면 그때 한다) |
| `SUCCEEDED` · `inStock: false` | 품절 확인 → 사유 `OUT_OF_STOCK` | 한다 |
| `FAILED` · `PRODUCT_NOT_FOUND` | 상품 없음 · 거래 중단 → 사유 `PRODUCT_NOT_FOUND` | 한다 |
| `NEEDS_AUTH` | 로그인 필요. **거래 불가가 아니다** | 하지 않는다. 작업을 멈춘다 |
| `FAILED` · `LOOKUP_ERROR` · `EXPIRED` | 조회 실패 (실행기 오프라인 포함). 품절이 아니다 | 하지 않는다. 작업을 멈춘다 |

### 대안 후보를 고르는 방법 (Python)

1. 검색 결과에서 재고가 있는 것만 후보다. 이 작업 품목들의 지정 상품과 이미 계획에 넣은 상품은 후보에서 뺀다 (한 주문에 같은 상품 · 옵션이 두 줄이면 실행기 `CREATE_CHECKOUT` 가 거절한다). 후보가 없거나 검색어 · 품목명이 모두 비었으면 그 품목은 계획에서 뺀다.
2. LLM(선택기)이 후보의 상품명을 보고 이 품목으로 쓸 수 있는 상품을 고른다 (프롬프트 `ai/app/prompts/purchase-pick.md`, 출력 `CandidatePick` = 상품 번호 목록). LLM 에는 품목명 · 대체 허용 조건 · 후보의 상품 번호 · 상품명만 보내고 **가격 · 배송비 · 수량 · 가격 기준 · 판매자는 보내지 않는다** (판매자는 개인 실명일 수 있다). 후보는 보여 줄 수 있는 것 중 앞에서 **20개까지만** 보여 준다 (상품 번호에 줄바꿈 · `|` 가 있으면 보여 주지 않는다). 상품명은 쇼핑몰에서 온 글이라 한 줄 · 200자로 정리해 넣고, 그 안의 지시문은 따르지 않게 한다.
3. LLM 답은 믿지 않는다: 검색 결과에 없는 번호 · 글자가 아닌 값 · 중복은 버리고, 품목당 **최대 3개**만 `LOOKUP_PRODUCT` 로 다시 조회한다. LLM 이 형식에 맞지 않게 답하면 그 품목만 계획에서 뺀다 (작업은 계속한다).
4. 다시 조회한 후보 중 쓸 수 있는 것에서 **배송비를 포함한 총비용(`qty` × `price` + `shippingFee`)이 가장 싼 것**을 코드가 고른다 ([도메인 규칙 발주 · 구매](../../docs/rules/domain.md#발주--구매) 4). 쓸 수 있는 것 = 재고 있음 · 단위를 바꿀 수 있음 · 옵션이 없거나 하나뿐 · 도착 예정일이 `neededBy` 이내 · 관리 단위 1당 가격이 `maxUnitPrice` 이하 (모르는 기준은 보지 않는다. Spring 검증이 같은 것을 다시 본다). 구매 설정의 `optionId` 는 지정 상품 것이라 대안에는 쓰지 않는다.
5. 후보를 조회하다 로그인 필요 · 조회 오류가 나면 지정 상품과 같이 작업을 멈춘다. 후보가 그사이 품절 · 없어졌으면 그 후보만 건너뛴다.
6. **지정 쇼핑몰 (#422)**: 1 ~ 5 를 주 거래처에서 먼저 한다. 쓸 수 있는 대안이 없을 때만(후보 없음 · 선택기 형식 오류 포함, 검증에서 떨어진 대안을 바꿀 후보가 없을 때도) 맥락의 `alternativeSuppliers` 를 앞에서부터 **품목당 3곳까지** 모두 같은 방법으로 찾는다 (쇼핑몰마다 검색 · 선택기 1번 · 조회 최대 3번, 요청에 `supplierId`). 작업 거래처 자신 · 같은 쇼핑몰 두 번은 건너뛴다. 모든 쇼핑몰의 쓸 수 있는 후보 중 총비용이 가장 싼 것 하나를 고른다 (같으면 앞 쇼핑몰). 어느 쇼핑몰에서든 로그인 필요 · 조회 오류면 작업을 멈춘다 (다음 쇼핑몰로 넘어가지 않는다). 후보에서 빼는 상품은 그 쇼핑몰로 이미 고른 다른 품목의 상품이다 (주 거래처 주문과는 다른 주문이 된다). 대안 사유(`alternative`)는 처음 확인된 사유 그대로다.

- `purchase-lookups` 는 Spring 이 조회를 마치고 결과를 돌려준다 (동기). 조회 실패 · 시간 초과(연결 3초 · 응답 10초)도 200 + `FAILED` · `LOOKUP_ERROR` 로 준다. `commandId` 는 Spring 이 만든다. Python 은 조회 · 검색 응답을 **60초**까지 기다린다 (넘으면 조회 중단이 아니라 통신 오류로 보고 같은 조회를 다시 보낸다). 🚨 실행기 전달 방식이 정해지면 Spring 의 대기 시간도 이 안에 들어야 한다.
- 로그인 대기 뒤 재개(`WAITING_AUTH`)는 발주 실행(#40)에서 정한다. 발주 제안은 첫 버전에서 작업을 실패로 끝내고 사장님이 다시 시작한다.

### 검증에서 떨어진 뒤 (Python)

`validate` 가 `valid: false` 면 Python 은 `issues` 를 보고 계획을 고쳐 다시 검증한다. **검증은 한 작업에 최대 3번**이고, 그 안에 통과하지 못하면 저장하지 않고 작업을 실패(`VALIDATION_FAILED`)로 끝낸다. 고치고 나서 계획에 남은 줄이 없으면 다시 검증하지 않고 "넣을 품목 없음"(`NO_PLAN`)으로 끝낸다 (역시 저장하지 않는다).

| 걸린 줄 | `issues[].code` | Python 이 하는 일 |
|---|---|---|
| 지정 상품 줄 (`alternative: null`) | `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` | 확인된 사유다. 그 품목의 대안을 찾아(위 방법, 품목당 검색 · LLM 1번) 줄을 바꾼다. `checks` 의 `outcome` 은 그 코드가 된다 |
| 대안 줄 | `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `SUBSTITUTE_NOT_ALLOWED` | 그 대안을 버리고, 이미 조회해 둔 후보 중 총비용이 다음으로 싼 것으로 바꾼다 (다시 검색 · 조회하지 않는다). 남은 후보가 없으면 그 품목을 계획에서 빼고, `checks` 에 `planned: false` 와 떨어진 코드 `rejectedCode` 를 남긴다 |
| 그 밖 | 다른 코드 (`QTY_MISMATCH` · `PRODUCT_MISMATCH` · `ALTERNATIVE_UNCONFIRMED` · 모르는 코드 등), `itemId` 가 없거나 계획에 없는 품목, `issues` 가 빈 실패 | 고치지 않고 작업을 실패로 끝낸다. 한 문제라도 여기에 들면 전체가 실패다 |

- 그래서 위 세 코드는 **`itemId` 를 꼭 넣어** 주세요. 한 품목에 문제가 여럿이면 Python 은 목록에서 먼저 나온 코드를 사유로 쓴다.
- 다시 보낸 계획의 대안 줄은 사유가 `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` 일 수 있다. 이때 지정 상품은 품절이 아니다. Spring 은 이 사유를 이 작업의 지정 상품 조회 기록을 가격 · 도착 기준에 다시 대어 확인한다 ([도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안) 9).
- 제안 `generationContext.validations` 에 검증을 부른 횟수를 남긴다 (1 = 한 번에 통과). `evidence.validation` 은 통과한 마지막 검증 결과다.

## 맥락 `context.response.json`

| 키 | 뜻 |
|---|---|
| `baseDate` | 기준 날짜 (한국 날짜) |
| `supplier` | 이 작업의 거래처. 맥락 전용 모양이다: `PurchaseSupplierResponse` 의 `id` 를 payload 와 같은 이름 `supplierId` 로 주고, 연락처(개인 번호일 수 있다) · 출처 · 시각은 넣지 않는다 |
| `items[]` | 이 작업의 품목. 필요량 칸은 [발주 필요량](../../docs/rules/domain.md#발주-필요량) `PurchaseNeedResponse` 와 같은 이름 · 같은 계산이다. 계산하지 못한 값은 `null` (0 이 아니다) |
| `items[].reasons` | 발주 필요량 사유 코드 (`NOT_INITIALIZED` · `CHECK_NEEDED` · `NO_TARGET` · `NO_PACK_SIZE` 등). 필요량(`needQty`)이 `null` 이거나 0 인 품목은 계획에 넣지 않고 근거(`evidence.needs`)에만 남긴다. `orderQty` 는 품목 포장 기준이라 참고만 하고, 실제 수량은 고른 상품 기준으로 Spring 이 검사한다 |
| `items[].neededBy` | 이 날까지 도착해야 하는 날. 아직 계산하지 않으면 `null` 이고, 그때는 도착일 검사를 하지 않는다 (소진 예상일은 #118 2단계) |
| `items[].purchaseConfig` | 품목 구매 설정. 칸 이름은 [거래처 · 품목 구매 설정](../../docs/rules/domain.md#거래처--품목-구매-설정) 7 과 같다. 설정이 없으면 `null` |

## 계획 `validate.request.json` = 제안 payload 의 바탕

| 키 | 뜻 |
|---|---|
| `supplierId` | 맥락의 거래처. 다르면 Spring 이 거절한다 |
| `items[].productRef` · `productName` · `optionId` · `sellerName` | 고른 상품 (`LOOKUP_PRODUCT` 결과의 `productId` · `name` · 옵션 · `sellerName`). 옵션 = 구매 설정의 `optionId`(상품에 있어야 한다). 설정이 없으면 상품 옵션이 하나뿐일 때 그것, 상품에 옵션이 없으면 `null`(`API` 거래처 상품, 칸은 빼지 않는다). 설정한 옵션이 상품에 없거나 옵션이 여럿인데 설정이 없으면 계획에서 뺀다 (`OPTION_UNKNOWN`). Spring `PRODUCT_MISMATCH` 와 같은 기준이다 |
| `items[].qty` | 주문 수량 (그 상품 개수, 1 이상 정수) = ⌈`needQty` ÷ `unitsPerOrder`⌉ |
| `items[].unitsPerOrder` | 상품 1개에 든 양 (**품목 관리 단위**). 조회 결과의 `packQty` · `packUnit` 을 품목 단위로 바꾼 값. 예) 우유 1L × 10개 = 10000 (ml). 품목 `packSize` 와 다를 수 있다. Python 이 아는 `packUnit` (대소문자 · 앞뒤 공백 무시): `G` ← `g` · `kg`, `ML` ← `ml` · `l`, `EA` ← `ea` · `개`. 그 밖이면 계획에서 뺀다 (`UNIT_UNKNOWN`). 🚨 가정: 실행기 `packUnit` 표기는 아직 정해지지 않았다 |
| `items[].unitPrice` · `shippingFee` · `expectedArrival` · `checkedAt` | 조회 결과의 가격 · 배송비 · 도착 예정일 · 조회 시각 |
| `items[].alternative` | 지정 상품을 쓰지 않았으면 `{ reason, designatedProductRef }`, 지정 상품이면 `null` |

- `alternative.reason`: `OUT_OF_STOCK`(품절) · `PRODUCT_NOT_FOUND`(상품 없음 · 거래 중단) · `PRICE_LIMIT_EXCEEDED`(가격 기준 초과) · `ARRIVAL_TOO_LATE`(필요일까지 못 옴) · `NO_DESIGNATED_PRODUCT`(지정 상품을 정하지 않아 검색으로 고름, 이때만 `designatedProductRef` 가 `null`)
- 🚨 가정: 배송비는 **품목 줄마다 한 번** 셉니다 (목업 쇼핑몰이 상품마다 배송비를 준다). 같은 판매자 묶음 배송은 아직 반영하지 않아 실제보다 크게 잡힐 수 있습니다.

### Spring 검증 (`validate`) 이 볼 것

| 코드 (예) | 언제 |
|---|---|
| `ITEM_NOT_IN_JOB` | 이 작업에 없는 품목 · 같은 품목 두 번 |
| `SUPPLIER_MISMATCH` | `supplierId` 가 작업의 거래처가 아님 |
| `PRODUCT_MISMATCH` | 계획 줄이 Spring 이 이 작업에서 처리한 그 상품의 마지막 조회 결과와 다름 (가격 · 배송비 · 포장 → `unitsPerOrder` · 판매자 · 옵션 · 도착 예정일), 또는 조회한 적이 없는 상품 |
| `QTY_MISMATCH` | `qty` ≠ ⌈`needQty` ÷ `unitsPerOrder`⌉ |
| `PRICE_LIMIT_EXCEEDED` | 관리 단위 1당 가격(`unitPrice` ÷ `unitsPerOrder`) > `maxUnitPrice`, 또는 같은 거래처 이력 대비 상승률 > `allowedPriceIncreaseRate` |
| `ARRIVAL_TOO_LATE` | `expectedArrival` > `neededBy` |
| `SUBSTITUTE_NOT_ALLOWED` | 대안 상품이 대체 허용 조건(브랜드 · 규격 · 보관)에 맞지 않음 |
| `ALTERNATIVE_UNCONFIRMED` | 대안 사유가 확인되지 않음 (예: 이 작업에서 처리한 지정 상품 조회가 품절이 아니었음) |
| `DUPLICATE_PRODUCT` | 다른 품목 줄이 이미 고른 상품 · 옵션 (실행기 `CREATE_CHECKOUT` 는 같은 상품 · 옵션 두 줄을 거절한다). 둘째 줄에 붙는다. Python 은 검증 전에 같은 상품 · 옵션의 뒤 품목을 빼서 보내지 않는다 (`checks.outcome` = `DUPLICATE_PRODUCT`) |

- 코드는 Python 이 문자열로 받습니다 (모르는 코드가 와도 결과 전체를 버리지 않는다). `message` 는 사장님에게 그대로 보여 줄 수 있는 문장입니다.
- `calculated` 는 계산할 수 있을 때만 주고, 아니면 `null` 입니다. 총액 = 줄 금액 합 + 배송비 합.
- 필요량이 있는데 계획에 없는 품목은 **거절하지 않습니다.** 상품을 찾지 못한 품목 하나 때문에 나머지 발주까지 막지 않기 위해서입니다. 빠진 품목은 `evidence.checks` 에 `planned: false` 로 남고, 제목 · 요약에 적히며, 발주 필요 목록에도 계속 나옵니다 (필요량은 요청 때마다 계산).

## 제안 저장 `suggestion.request.json`

- `title` 은 200자, `summary` 는 500자 이내로 보냅니다 (Spring 저장 API 한도. 글자 수는 Spring 과 같게 이모지를 2자로 센다). 제목은 거래처명 · 품목명을 80자까지만 쓰고 넘으면 끝을 `…` 로 줄입니다. 요약은 품목명을 40자까지만 쓰고, 한도 안에 드는 품목까지만 나열한 뒤 나머지를 `외 N개` 로 줄입니다. 품목마다의 결과는 줄이지 않고 `evidence.checks` 에 다 남습니다.
- `payload` = 검증을 통과한 계획 + Spring 이 계산한 `items[].lineAmount` · `totalAmount`.
- `evidence`
  - `needs`: 품목별 필요량 근거 (맥락 값 사본)
  - `checks`: 필요량이 있는 품목마다 지정 상품 확인 결과 `{ itemId, productRef, outcome, planned }`. `outcome` 은 **지정 상품**을 확인한 결과다: `OK` · 위 `alternative.reason` 코드 · `DESIGNATED_URL_ONLY` · `UNIT_UNKNOWN`(상품 포장 단위를 품목 관리 단위로 바꿀 수 없음) · `OPTION_UNKNOWN`(살 옵션을 정할 수 없음) · `PRODUCT_DATA_INVALID`(조회 결과를 계획에 쓸 수 없음: 요청과 다른 `productId` · 빈 상품명 · 빈 판매자) · `DUPLICATE_PRODUCT`(앞 품목이 같은 상품 · 옵션을 이미 계획해 뺌). `planned` 는 계획에 넣었는지다. `outcome` 이 `alternative.reason` 코드일 때 `planned: true` 면 대안 상품으로 계획했고, `false` 면 쓸 수 있는 대안이 없었다 (따로 `NO_CANDIDATE` 코드를 두지 않는다). 대안을 찾았지만 Spring 검증에서 떨어져 뺐을 때만 `rejectedCode`(떨어진 검증 코드) 칸이 더 붙는다. 지정 쇼핑몰에서 대안을 골라 이 제안에서 뺐으면 `planned: false` 에 `alternativeSupplierId`(고른 쇼핑몰) 칸이 붙는다 (#422, 이때 `rejectedCode` 는 없다)
  - `validation`: 통과한 검증 응답
- 저장은 검증 통과(`PENDING`)만 합니다. 쿠폰과 달리 보류(`NEEDS_FIX`) 제안을 만들지 않습니다.

## #162 P3 초안과 다른 점

- `sellerName` · `shippingFee` · `expectedArrival` · `checkedAt` · `alternative` 를 **품목 줄마다** 둡니다. 대안을 고르면 품목마다 판매자 · 배송이 달라질 수 있고, 실행기 `CREATE_CHECKOUT` 도 품목마다 판매자를 받습니다.
- `deliverBy` 는 payload 에 두지 않습니다. 승인(#400)이 승인 범위(`approved_scope`)의 품목마다 `deliverBy` = 그 줄의 `expectedArrival` 로 채웁니다. 도착 예정일이 이미 지난 추천안은 승인하지 않습니다 (409, [domain.md 발주 추천안 검토 · 승인](../../docs/rules/domain.md#발주-추천안-검토--승인)).
