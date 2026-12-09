# 발주 제안 내부 API 계약 예시 (#39 · #305 · #460 · #463 · #580)

Python AI 워커 ↔ Spring 이 발주 제안(`PURCHASE_SUGGEST`)에서 주고받는 JSON 예시입니다. 제안 단위는 **품목**입니다 (#452 · #457). Python 쪽(#460)과 Spring 쪽(#463)이 이 모양으로 맞췄습니다. 모양이 바뀌면 이 파일을 먼저 고칩니다. Spring 쪽 규칙은 [도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안)에 있습니다.
Python(`ai/tests`)과 Java(`PurchaseSuggestContractTest`)가 같은 파일로 모양을 검증합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | 비고 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/purchase-context` 응답 | 품목 하나 + 제휴 쇼핑몰 |
| `lookup.request.json` · `search.request.json` | `POST /internal/ai-jobs/{jobId}/purchase-lookups` 요청 — 상품 하나 조회 · 검색 | `supplierId` · `mallKey` 로 쇼핑몰을 정한다 |
| (응답 `200`) [`../executor/result.*.json`](../executor/README.md#결과) | 위 API 응답 = 실행기 결과 모양 그대로 | `API` 거래처 · 바로 끝나는 경우 |
| `lookup.accepted.response.json` · `search.accepted.response.json` | 위 API 응답 `202` — 실행기에 조회 명령을 보냄 | `BROWSER` 쇼핑몰. 🚨 Spring 쪽 구현 전 (Python 은 됨, [아래](#실행기-조회-browser)) |
| (응답) [`../executor/result.*.json`](../executor/README.md#결과) | `GET /internal/ai-jobs/{jobId}/purchase-lookups/{commandId}` 응답 `200` — 실행기 조회 결과 | 아직이면 `202` (본문 없음). 🚨 Spring 쪽 구현 전 |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/purchase-plans/validate` 요청 | 계획 = 품목 하나의 `designated` + `candidates` |
| `validate.valid.response.json` · `validate.partial.response.json` | 위 API 응답 — 모두 통과 · 후보 하나만 통과 | 후보마다 통과 여부 · 문제 · 계산 |
| `suggestion.request.json` | `POST /internal/ai-jobs/{jobId}/suggestions` 요청 (`suggestionType: PURCHASE`) | payload = 품목 하나의 후보 목록 |
| `alternatives.input.json` · `validate.manual.request.json` · `validate.alternatives.request.json` | "대안 추천 받기" 작업 입력 · 계획 (단골 가게 · 쇼핑몰 주 거래처) | Spring · Python 모두 됨 ([아래](#대안-추천-받기)) |

- 작업 입력(`POST /jobs` 의 `input`)은 빈 객체 `{}` 입니다. 주 거래처 · 품목은 Spring 이 작업 행(`request_params = { supplierId, itemIds: [itemId] }`)에 두고 맥락으로 줍니다.
- 작업 결과: 제안을 저장하면 `SUCCEEDED` 입니다. 저장하지 못하면 `FAILED` 이고 실패 코드(`ai_job.error_code`)는 넷입니다 (모든 작업 공통 코드는 [ai/README](../../ai/README.md#작업-api-spring--python)). 검증을 통과하지 못하면 `VALIDATION_FAILED`, 넣을 후보가 없으면(`NO_PLAN`) `GENERATION_FAILED` 입니다. 상품 조회가 멈추면 원인을 나눕니다: 쇼핑몰 로그인 필요 · 세션 만료(`AUTH_REQUIRED` · `SESSION_EXPIRED`)는 `MALL_AUTH_REQUIRED`, 그 밖의 조회 오류는 `LOOKUP_FAILED` 입니다 (화면이 "쇼핑몰 다시 연결" · "잠시 뒤 다시"를 안내한다). 세부 사유는 오류 상세에만 둡니다.
- 금액 · 수량: Spring 은 숫자로 내보내고, Python 은 Decimal 을 **문자열**(`"10000"`)로 보냅니다. 양쪽 모두 둘 다 받습니다. 단, 상품 조회에서 온 값(`unitPrice` · `shippingFee`)은 실행기 계약대로 원 단위 정수입니다.
- 날짜는 한국 날짜 `YYYY-MM-DD`(숫자는 날짜로 읽지 않는다), 시각은 오프셋이 있는 ISO 8601 입니다.

## 정한 것 (#452 · #457 · #463)

| 항목 | 정한 것 |
|---|---|
| 한 작업의 범위 | **품목 하나 = 작업 하나 = 제안 하나.** 사장님이 재고 부족 알림에서 "발주 신청"을 누르면 그 품목으로 작업을 시작한다. 그 품목에 열린 제안(검토 대기 · 보류)이 있으면 새 작업을 만들지 않는다 (Spring) |
| 업무 키 | `purchase:store:{storeId}:item:{itemId}:{그 품목에서 마지막으로 결정된 제안 번호, 없으면 0}` (Spring 이 정한다) |
| 대상 | 주 거래처가 `API` · `BROWSER` 인 품목. 단골 가게(`MANUAL`) 품목은 작업을 만들지 않는다 (단골 가게 제안은 #423) |
| 후보 | 지정 상품이 쓸 수 있으면(`OK`) 후보는 **지정 상품 하나**다 (대안을 찾지 않는다). 확인된 사유가 있으면 지정 상품은 후보에 넣지 않고, **같은 쇼핑몰(주 거래처)과 제휴 쇼핑몰을 모두** 찾아 총비용이 싼 대안을 **최대 2개** 넣는다 |
| 순위 | 총비용(`qty` × `unitPrice` + `shippingFee`) 오름차순. Python 이 조회 값으로 정렬해 검증을 보내고, 저장 때 Spring 이 계산한 `totalAmount` 로 다시 정렬한다. **첫 후보가 추천**이다. 같으면 같은 쇼핑몰 후보가 앞이다 |
| 승인 | 사장님이 후보 하나를 고른다. 품목마다 하나만 승인되므로 중복 승인이 없다. 승인 요청은 그 버전의 제안 번호(경로) + `candidateId` 다. `candidateId` 는 **Spring 이 제안을 저장할 때** 후보마다 붙인다 (`C1` · `C2`, Python 은 만들지 않는다). 후보 순서는 다시 정렬 · 새 버전에 바뀔 수 있어 쓰지 않는다 |
| 상품 확인 | Python 이 `purchase-lookups` 로 요청하고 **Spring 이 쇼핑몰의 주문 방식에 맞게** 처리한다: `API` 는 거래처 서버 조회, `BROWSER`(제휴몰 포함)는 실행기 `LOOKUP_PRODUCT` · `SEARCH_PRODUCTS`. 응답은 실행기 결과 모양으로 맞춘다. Spring 은 이 작업에서 처리한 조회 결과를 **쇼핑몰별로** 남겨 검증 때 대조한다. `BROWSER` 는 실행기에 명령을 보내고 Python 이 결과를 묻는다 ([실행기 조회](#실행기-조회-browser)). 🚨 Spring 쪽 #580 구현 전까지는 Spring 이 목업 쇼핑몰을 임시로 직접 조회하고 모든 쇼핑몰이 같은 목업 상품을 본다 ([도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안) 4) |
| 계산 · 검사 | 필요량 · 주문 수량 · 금액 · 가격 기준 · 도착일 · 대체 허용 조건은 **Spring 이** `validate` 에서 후보마다 다시 계산한다. 후보의 상품 값(가격 · 포장 · 판매자 · 옵션 · 도착일)도 Spring 이 처리한 그 쇼핑몰 조회 결과와 대조한다 ([AI 규칙 기본 원칙](../../docs/rules/ai.md#기본-원칙) 숫자는 서버가) |
| 거래처 ↔ 제휴몰 | 거래처 표의 `supplier.mall_key` (비어 있을 수 있음, 매장 안에서 유일). 사장님이 제휴몰을 거래처로 등록할 때와, 등록 안 된 제휴몰 후보를 승인해 거래처를 자동으로 만들 때(`source = DISCOVERED`) 채운다. 쇼핑몰 이름으로 대조하지 않는다 |
| 작업 실패 코드 | `VALIDATION_FAILED` · `GENERATION_FAILED`(후보 없음) · `MALL_AUTH_REQUIRED`(조회 중 쇼핑몰 로그인 필요) · `LOOKUP_FAILED`(조회 오류). 그 밖의 세부 사유는 오류 상세에만 둔다 |

### 미정

- **주소(`productUrl`)만 있는 지정 상품을 조회하는 방법**: 실행기 `LOOKUP_PRODUCT` 는 `productId` 로만 조회한다. 주소 → 상품 코드 변환이나 조회 명령에 주소 칸을 더하는 방법을 정해야 한다. 정하기 전까지 Python 은 이런 품목을 **검색으로 바꿔 사지 않고** 계획을 보내지 않는다 (`designated.outcome` = `DESIGNATED_URL_ONLY`). Spring 도 이런 품목을 지정 상품으로 보고 `NO_DESIGNATED_PRODUCT` 를 받지 않는다. 지정 상품부터 확인한다는 규칙([도메인 규칙 발주 · 구매](../../docs/rules/domain.md#발주--구매) 2)을 지키기 위해서다.
- 🚨 **옵션 없는 `BROWSER` 상품의 주문**: 후보의 `optionId` 는 상품에 옵션이 없으면 `null` 이다. 지금 옵션이 없는 상품은 `API` 거래처에서만 나온다 (Spring 이 `options: []` 로 준다. 목업 쇼핑몰 상품은 모두 옵션이 있다). 실행기 `CREATE_CHECKOUT` 는 아직 옵션을 꼭 받으므로, 실제 쇼핑몰 상품에 옵션이 없을 때 주문을 어떻게 보낼지는 발주 실행에서 정한다.

## 흐름

1. Python 이 `purchase-context` 로 주 거래처 · 제휴 쇼핑몰 · 품목 필요량 · 구매 설정을 읽는다. 필요량(`needQty`)이 null · 0 이면 계획을 보내지 않고 `NO_PLAN` 으로 끝낸다.
2. 지정 상품(`purchaseConfig.productRef`)을 주 거래처에서 `LOOKUP_PRODUCT` 로 확인한다 (`supplierId` · `mallKey` 는 null). 지정 상품이 없으면 `designated.outcome` = `NO_DESIGNATED_PRODUCT` 로 대안을 찾는다.
3. 쓸 수 있으면(`OK`) 후보는 지정 상품 하나다. 확인된 사유가 있으면 같은 쇼핑몰과 맥락의 `partnerMalls` 를 모두 찾아 총비용이 싼 대안 최대 2개를 후보로 한다 (아래 [대안 후보를 고르는 방법](#대안-후보를-고르는-방법-python)).
4. 검색 결과(`ProductSummary`)에는 도착 예정일 · 포장 · 옵션이 없다. 고른 후보는 **그 쇼핑몰에서 `LOOKUP_PRODUCT` 로 다시 조회**하고, 계획에는 그 조회 결과의 값을 쓴다.
5. 계획을 `purchase-plans/validate` 로 검증한다. 지정 상품 후보가 가격 기준 초과 · 도착 늦음으로 떨어지면 그것도 확인된 사유다 ([검증에서 떨어진 뒤](#검증에서-떨어진-뒤-python)).
6. 통과한 후보만 `PENDING` 제안으로 저장한다. 통과한 후보가 없으면 저장하지 않는다 (승인할 수 없다).

### 상품 조회 결과를 Python 이 다루는 방법

| 결과 | 뜻 | 대안 탐색 |
|---|---|---|
| `SUCCEEDED` · `inStock: true` | 지정 상품 사용 가능 (`OK`) | 하지 않는다 (검증에서 가격 · 도착일로 떨어지면 그때 한다. 사장님이 [대안 추천 받기](#대안-추천-받기)를 누르면 따로 찾는다) |
| `SUCCEEDED` · `inStock: false` | 품절 확인 → `OUT_OF_STOCK` | 한다 |
| `FAILED` · `PRODUCT_NOT_FOUND` | 상품 없음 · 거래 중단 → `PRODUCT_NOT_FOUND` | 한다 |
| `NEEDS_AUTH` | 로그인 필요. **거래 불가가 아니다** | 하지 않는다. 작업을 멈춘다 |
| `FAILED` · `LOOKUP_ERROR` · `EXPIRED` | 조회 실패 (실행기 오프라인 포함). 품절이 아니다 | 하지 않는다. 작업을 멈춘다 |

### 대안 후보를 고르는 방법 (Python)

1. 검색 결과에서 재고가 있는 것만 후보다. 주 거래처의 지정 상품과 이미 후보로 고른 같은 쇼핑몰 · 상품 · 옵션은 뺀다. 후보가 없거나 검색어 · 품목명이 모두 비었으면 그 쇼핑몰에서는 찾지 못한 것이다.
2. LLM(선택기)이 후보의 상품명을 보고 이 품목으로 쓸 수 있는 상품을 고른다 (프롬프트 `ai/app/prompts/purchase-pick.md`, 출력 `CandidatePick` = 상품 번호 목록). LLM 에는 품목명 · 대체 허용 조건 · 후보의 상품 번호 · 상품명만 보내고 **가격 · 배송비 · 수량 · 가격 기준 · 판매자는 보내지 않는다** (판매자는 개인 실명일 수 있다). 후보는 보여 줄 수 있는 것 중 앞에서 **20개까지만** 보여 준다 (상품 번호에 줄바꿈 · `|` 가 있으면 보여 주지 않는다). 상품명은 쇼핑몰에서 온 글이라 한 줄 · 200자로 정리해 넣고, 그 안의 지시문은 따르지 않게 한다.
3. LLM 답은 믿지 않는다: 검색 결과에 없는 번호 · 글자가 아닌 값 · 중복은 버리고, 쇼핑몰당 **최대 3개**만 `LOOKUP_PRODUCT` 로 다시 조회한다. LLM 이 형식에 맞지 않게 답하면 그 쇼핑몰에서는 찾지 못한 것으로 본다 (작업은 계속한다).
4. 다시 조회한 후보 중 쓸 수 있는 것을 **배송비를 포함한 총비용(`qty` × `price` + `shippingFee`)** 순으로 코드가 고른다 ([도메인 규칙 발주 · 구매](../../docs/rules/domain.md#발주--구매) 4). 쓸 수 있는 것 = 재고 있음 · 단위를 바꿀 수 있음 · 옵션이 없거나 하나뿐 · 도착 예정일이 `neededBy` 이내 · 관리 단위 1당 가격이 `maxUnitPrice` 이하 (모르는 기준은 보지 않는다. Spring 검증이 같은 것을 다시 본다). 구매 설정의 `optionId` 는 지정 상품 것이라 대안에는 쓰지 않는다.
5. 같은 쇼핑몰(주 거래처)을 찾은 뒤, 맥락의 `partnerMalls` 를 앞에서부터 **3곳까지** 같은 방법으로 **모두** 찾는다. 주 거래처에서 2개를 찾았어도 제휴몰까지 찾는다 (제휴몰이 더 싸면 그것이 추천이 되어야 요약의 "배송비 포함 가장 쌈"이 맞다). 요청에서 등록한 제휴몰은 `supplierId`, 아니면 `mallKey` 로 가리킨다. 모든 쇼핑몰에서 모은 것 중 총비용이 싼 순서로 **최대 2개**가 후보다 (같으면 같은 쇼핑몰이 앞). 나머지는 예비로 두고, 대안이 검증에서 떨어지면 채워 넣는다 ([검증에서 떨어진 뒤](#검증에서-떨어진-뒤-python)).
6. 어느 쇼핑몰에서든 후보를 조회하다 로그인 필요 · 조회 오류가 나면 작업을 멈춘다 (다음 쇼핑몰로 넘어가지 않는다). 후보가 그사이 품절 · 없어졌으면 그 후보만 건너뛴다.

- `purchase-lookups` 는 `API` 거래처면 Spring 이 조회를 마치고 결과를 돌려준다 (`200`). 조회 실패 · 시간 초과(연결 3초 · 응답 10초)도 `200` + `FAILED` · `LOOKUP_ERROR` 로 준다. `commandId` 는 Spring 이 만든다. `BROWSER` 쇼핑몰은 `202` 로 명령을 주고 Python 이 결과를 묻는다 ([실행기 조회](#실행기-조회-browser)). Python 은 `purchase-lookups` 응답을 **60초**까지 기다린다 (넘으면 조회 중단이 아니라 통신 오류로 보고 같은 조회를 다시 보낸다). Spring 의 처리(실행기 바쁨 재시도 포함)는 이 안에 끝나야 한다.
- 로그인이 필요하면 작업을 실패로 끝내고, 사장님이 쇼핑몰을 다시 연결한 뒤 다시 시작한다. 로그인 대기 뒤 재개(`WAITING_AUTH`)는 하지 않는다. 발주 실행(주문서 만들기)도 같다 ([AI 규칙 상태 저장 · 재개](../../docs/rules/ai.md#상태-저장--재개)).

### 검증에서 떨어진 뒤 (Python)

**검증은 한 작업에 최대 3번**이다. 그 안에 통과하지 못하면 저장하지 않고 작업을 실패(`VALIDATION_FAILED`)로 끝낸다. 통과한 후보가 하나도 남지 않으면 저장하지 않고 "넣을 후보 없음"(`NO_PLAN`)으로 끝낸다.

| 떨어진 곳 · 코드 | Python 이 하는 일 |
|---|---|
| 지정 상품 후보의 `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` | 확인된 사유다. 지정 상품을 후보에서 빼고 `designated.outcome` 을 그 코드로 바꾼 뒤 대안을 찾는다 |
| 대안 후보의 `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `SUBSTITUTE_NOT_ALLOWED` | 그 후보만 뺀다. 이미 조회해 둔 다음 후보가 있으면 채워 넣는다 (다시 검색하지 않는다). `evidence.dropped` 에 남긴다 |
| 계획 전체 `issues`, 후보의 그 밖 코드 (`QTY_MISMATCH` · `PRODUCT_MISMATCH` · `ALTERNATIVE_UNCONFIRMED` · `DUPLICATE_PRODUCT` · 모르는 코드) | 고치지 않고 작업을 실패로 끝낸다 |

- 다시 보낸 계획의 대안 후보는 사유가 `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` 일 수 있다. 이때 지정 상품은 품절이 아니다. Spring 은 이 사유를 이 작업의 **주 거래처** 지정 상품 조회 기록을 가격 · 도착 기준에 다시 대어 확인한다 ([도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안) 9).
- 제안 `generationContext.validations` 에 검증을 부른 횟수를 남긴다 (1 = 한 번에 통과). `evidence.validation` 은 통과한 마지막 검증 결과다.

## 맥락 `context.response.json`

| 키 | 뜻 |
|---|---|
| `baseDate` | 기준 날짜 (한국 날짜) |
| `supplier` | 그 품목의 주 거래처. 맥락 전용 모양이다: `PurchaseSupplierResponse` 의 `id` 를 `supplierId` 로 주고, 연락처(개인 번호일 수 있다) · 출처 · 시각은 넣지 않는다 |
| `partnerMalls[]` | 대안을 찾을 제휴 쇼핑몰 (서비스 설정 `app.purchase.partner-malls` 순서). `mallKey` = 설정의 쇼핑몰 키, `supplierId` = 그 `mall_key` 를 가진 이 매장 거래처가 있으면 그 번호, 아니면 `null`. 주 거래처와 `mall_key` 가 같은 쇼핑몰은 넣지 않는다 |
| `item` | 그 품목. 필요량 칸은 [발주 필요량](../../docs/rules/domain.md#발주-필요량) `PurchaseNeedResponse` 와 같은 이름 · 같은 계산이다. 계산하지 못한 값은 `null` (0 이 아니다) |
| `item.reasons` | 발주 필요량 사유 코드 (`NOT_INITIALIZED` · `CHECK_NEEDED` · `NO_TARGET` · `NO_PACK_SIZE` 등). `orderQty` 는 품목 포장 기준이라 참고만 하고, 실제 수량은 고른 상품 기준으로 Spring 이 검사한다 |
| `item.neededBy` | 이 날까지 도착해야 하는 날. 아직 계산하지 않으면 `null` 이고, 그때는 도착일 검사를 하지 않는다 (소진 예상일은 #118 2단계) |
| `item.purchaseConfig` | 품목 구매 설정. 칸 이름은 [거래처 · 품목 구매 설정](../../docs/rules/domain.md#거래처--품목-구매-설정) 7 과 같다. 설정이 없으면 `null` |

## 조회 요청 `lookup.request.json` · `search.request.json`

- `supplierId` 와 `mallKey` 중 **하나만** 넣거나 둘 다 `null` 이다. 둘 다 `null` 이거나 `supplierId` 가 주 거래처면 주 거래처다.
- 등록한 거래처(주 거래처 · 거래처로 등록한 제휴몰)는 `supplierId`, 거래처로 등록하지 않은 제휴몰은 `mallKey` 로 가리킨다. 등록한 제휴몰을 `mallKey` 로 가리켜도 같은 쇼핑몰로 받는다 (작업 도중 그 제휴몰이 거래처로 등록될 수 있다). 맥락에 없는 쇼핑몰 · 둘 다 보냄은 400 이다.
- Spring 은 조회 결과를 쇼핑몰별로 남긴다 (Redis `purchase:lookup:{jobId}:{supplier:번호 | mall:키}:{productId}`). 그래서 다른 쇼핑몰에서 조회한 상품을 후보로 내면 `PRODUCT_MISMATCH` 다.

## 실행기 조회 (`BROWSER`)

🚨 #580. Python 쪽은 됐다 (`ai/app/item_lookups.py`). Spring 쪽은 구현 전이라 지금 Spring 은 `BROWSER` 도 목업 쇼핑몰을 직접 조회해 `200` 으로 준다 (Python 은 `200` 이면 지금처럼 그 결과를 쓴다).

조작하는 쪽이 발주 제안 작업을 돌리는 그 워커라서, 그래프를 멈췄다 재개하지 않고 한 작업 안에서 끝낸다.

1. Python → Spring `POST /internal/ai-jobs/{jobId}/purchase-lookups` (요청 모양은 위와 같다)
2. Spring 이 응답한다

   | 경우 | 응답 |
   |---|---|
   | `API` 거래처 | `200` + 실행기 결과 모양 (지금과 같다) |
   | `BROWSER` · 쇼핑몰 연결이 `CONNECTED` 가 아님 | `200` + `NEEDS_AUTH` (명령을 만들지 않는다) |
   | `BROWSER` · 실행기 주소 없음 · 보내기 실패 · 실행기가 계속 바쁨 | `200` + `FAILED` · `LOOKUP_ERROR` |
   | `BROWSER` · 실행기가 명령을 받음 | `202` + `lookup.accepted.response.json` · `search.accepted.response.json` |

   - `202` 본문은 주문서 만들기의 토큰 응답([`../purchase-execute/token.response.json`](../purchase-execute/README.md))과 같은 모양이다: `{ commandId, commandToken, expiresAt, command }`. `command` 는 실행기에 보낸 `LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` 명령 그대로다.
   - Spring 은 명령 · 명령 전용 토큰을 만들어 커밋한 뒤 **트랜잭션 밖에서** 실행기에 보낸다.
   - 실행기가 바쁘면(`409 EXECUTOR_BUSY`) 5초 간격으로 3번까지 다시 보내고, 그래도 바쁘면 `200` + `FAILED` · `LOOKUP_ERROR` 다. 🚨 다른 매장의 주문서 만들기와 겹치면 발주 제안이 조회 오류로 멈출 수 있다.
3. Python 이 그 토큰으로 실행기 브라우저 도구를 부른다 ([브라우저 도구 계약](../browser-tools/README.md)). 모델은 부르지 않고 `open`(상품 `/goods/{productId}` · 검색 `/search?sword=…`) → `finish` 를 고정으로 보낸다. 화면이 답이 아니면(`NOT_ANSWER_PAGE`) 조회 오류로 보고 그만두기(`abort`)를 보낸다. 도구가 `409 COMMAND_FINISHED` 를 주면(로그인 실패 등 실행기가 먼저 끝냄) 바로 결과를 묻는다.
4. 실행기가 화면을 읽어 Spring `/executor/commands/{commandId}/result` 로 보고한다. Spring 은 결과를 받을 때 지금처럼 조회 기록(Redis)을 남긴다.
5. Python → Spring `GET /internal/ai-jobs/{jobId}/purchase-lookups/{commandId}`

   | 경우 | 응답 |
   |---|---|
   | 결과를 받았음 | `200` + 실행기 결과 모양 |
   | 아직 | `202` (본문 없음) |
   | 이 작업이 발급한 조회 명령이 아님 | `404` |

   Python 은 1초 간격으로 **최대 30초** 묻는다. 그래도 `202` 면 그만두기(`abort`)를 보내고 `FAILED` · `LOOKUP_ERROR` 와 같게 보고 작업을 멈춘다 (조회 오류 → 멈춤, [위 6](#대안-후보를-고르는-방법-python)). 그만두기는 실행기 명령을 바로 끝내, 브라우저가 하나인 실행기에서 다른 매장 명령이 `EXECUTOR_BUSY` 로 막히지 않게 한다 ([브라우저 도구 명령 끝내기](../browser-tools/README.md#명령-끝내기)). Spring 은 늦게 온 결과도 받아 조회 기록에 남기지만 이 작업은 쓰지 않는다.

| 값 | 정한 것 | 이유 |
|---|---|---|
| 명령 만료 (`command.expiresAt`) | 발급 + 2분 | 조회 상한이 120초다 (`LOOKUP_LIMITS`) |
| 토큰 만료 (`expiresAt`) | 명령 만료 + 10분 | 주문서 만들기(#558)와 같은 규칙 |
| 명령 기록 | Redis `purchase:lookup-command:{commandId}` → `{ jobId, storeId, supplierId 또는 mallKey, type, productId 또는 keyword }`, TTL 1시간 (조회 기록과 같다) | 주문서와 달리 실행 기록(`execution`) 행이 없다. 결과를 받을 때 어느 작업 · 쇼핑몰의 조회 기록으로 남길지 알아야 한다 |
| 같은 조회를 다시 요청함 (Python 의 통신 오류 재시도) | 새 명령을 발급한다 | 조회는 다시 해도 문제가 없다 ([실행기 계약 같은 명령 재전송](../executor/README.md#같은-명령-재전송)) |
| `productUrl` 만 있는 지정 상품 | 바꾸지 않는다 (`DESIGNATED_URL_ONLY`) | [미정](#미정)의 따로 정할 문제다 |

## 계획 `validate.request.json`

| 키 | 뜻 |
|---|---|
| `itemId` | 이 작업의 품목. 다르면 `ITEM_NOT_IN_JOB` |
| `designated` | 지정 상품 확인 결과 `{ supplierId, productRef, outcome }`. `supplierId` 는 주 거래처 (아니면 `SUPPLIER_MISMATCH`). `outcome`: `OK` · `OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `NO_DESIGNATED_PRODUCT` · `DESIGNATED_URL_ONLY` · `UNIT_UNKNOWN` · `OPTION_UNKNOWN` · `PRODUCT_DATA_INVALID`, 단골 가게 "대안 추천 받기"면 `MANUAL_SUPPLIER`. 지정 상품 코드가 없으면(`NO_DESIGNATED_PRODUCT` · `MANUAL_SUPPLIER`, 주소만 있는 `DESIGNATED_URL_ONLY`) `productRef` 가 `null` 이다 |
| `candidates[]` | 후보 1 ~ 2개 (2개 넘으면 `TOO_MANY_CANDIDATES`). 칸은 아래 |

후보 칸:

| 키 | 뜻 |
|---|---|
| `supplierId` · `mallKey` | 후보의 쇼핑몰. **정확히 하나**만 (아니면 400). 주 거래처 · 맥락의 제휴몰만 (아니면 `SUPPLIER_MISMATCH`). 제휴몰은 등록 여부와 관계없이 `mallKey` 로 보내도 된다 (조회 기록 대조도 같은 쇼핑몰로 한다) |
| `productRef` · `productName` · `optionId` · `sellerName` | 고른 상품 (`LOOKUP_PRODUCT` 결과의 `productId` · `name` · 옵션 · `sellerName`). 옵션 = 지정 상품이면 구매 설정의 `optionId`(상품에 있어야 한다). 그 밖에는 상품 옵션이 하나뿐일 때 그것, 상품에 옵션이 없으면 `null`(`API` 거래처 상품, 칸은 빼지 않는다) |
| `qty` | 주문 수량 (그 상품 개수, 1 이상 정수) = ⌈`needQty` ÷ `unitsPerOrder`⌉ |
| `unitsPerOrder` | 상품 1개에 든 양 (**품목 관리 단위**). 조회 결과의 `packQty` · `packUnit` 을 품목 단위로 바꾼 값. 예) 우유 1L × 10개 = 10000 (ml). 아는 `packUnit` (대소문자 · 앞뒤 공백 무시): `G` ← `g` · `kg`, `ML` ← `ml` · `l`, `EA` ← `ea` · `개`. 🚨 가정: 실행기 `packUnit` 표기는 아직 정해지지 않았다 |
| `unitPrice` · `shippingFee` · `expectedArrival` · `checkedAt` | 조회 결과의 가격 · 배송비 · 도착 예정일 · 조회 시각 |
| `alternative` | 지정 상품이 아니면 `{ reason, designatedProductRef }`, 지정 상품이면 `null` |

- 계획은 `outcome` 이 `OK` · 대안 사유(`OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `NO_DESIGNATED_PRODUCT`)일 때만 보낸다. 그 밖의 결과면 후보를 만들지 않는다 (보내면 계획 전체 `ALTERNATIVE_UNCONFIRMED`).
- `outcome` 이 `OK` 면 후보는 주 거래처 지정 상품 하나(`alternative: null`)다.
- 대안 후보의 `alternative.reason` 은 `designated.outcome` 과, `alternative.designatedProductRef` 는 `designated.productRef` 와 같다. 다르면 `ALTERNATIVE_UNCONFIRMED`.
- 🚨 가정: 배송비는 **후보마다 한 번** 셉니다. 같은 판매자 묶음 배송은 아직 반영하지 않아 실제보다 크게 잡힐 수 있습니다.

## 검증 응답 `validate.*.response.json`

| 키 | 뜻 |
|---|---|
| `issues[]` | 계획 전체의 문제 `{ code, message }` (`ITEM_NOT_IN_JOB` · `SUPPLIER_MISMATCH` · `TOO_MANY_CANDIDATES` · `NO_NEED` · `ALTERNATIVE_UNCONFIRMED`). 하나라도 있으면 저장할 수 없다 |
| `candidates[]` | 요청 후보와 **같은 순서**로 `{ valid, issues[{ code, message }], calculated }`. `calculated` 는 `{ lineAmount, pricePerUnit, totalAmount }` (계산할 수 없으면 `null`) |
| `valid` | `issues` 가 비었고 통과한 후보가 하나 이상이면 `true` |

후보 문제 코드:

| 코드 | 언제 |
|---|---|
| `PRODUCT_MISMATCH` | 후보가 Spring 이 이 작업에서 **그 쇼핑몰로** 처리한 그 상품의 마지막 조회 결과와 다름 (가격 · 배송비 · 포장 → `unitsPerOrder` · 판매자 · 옵션 · 도착 예정일 · 조회 시각), 또는 조회한 적이 없거나 주문할 수 없는 상품 |
| `PACK_UNIT_UNKNOWN` | 상품 포장 단위를 품목 관리 단위로 바꿀 수 없음 |
| `QTY_MISMATCH` | `qty` ≠ ⌈`needQty` ÷ `unitsPerOrder`⌉ |
| `PRICE_LIMIT_EXCEEDED` | 관리 단위 1당 가격(`unitPrice` ÷ `unitsPerOrder`) > `maxUnitPrice`, 또는 후보 거래처의 이력 대비 상승률 > `allowedPriceIncreaseRate` (등록 안 된 제휴몰은 이력이 없다) |
| `ARRIVAL_TOO_LATE` | `expectedArrival` > `neededBy` |
| `SUBSTITUTE_NOT_ALLOWED` | 대안 상품이 대체 허용 조건(브랜드 · 규격 · 보관)에 맞지 않음 |
| `ALTERNATIVE_UNCONFIRMED` | 대안 사유가 확인되지 않음 (예: 주 거래처 지정 상품 조회가 품절이 아니었음), `OK` 인데 지정 상품이 아니거나 후보가 둘, 지정 상품 확인 결과와 사유가 다름 |
| `DUPLICATE_PRODUCT` | 앞 후보와 같은 쇼핑몰 · 상품 · 옵션. 둘째 후보에 붙는다 |

- 코드는 Python 이 문자열로 받습니다 (모르는 코드가 와도 결과 전체를 버리지 않는다). `message` 는 사장님에게 그대로 보여 줄 수 있는 문장입니다.

## 제안 저장 `suggestion.request.json`

- `payload` = `{ itemId, designated, candidates[] }`. 후보는 **통과한 후보만**, 계획 후보에 Spring 이 계산한 `lineAmount` · `totalAmount` 를 더한 것이다. Spring 은 저장 전에 다시 검증해 계획 전체 문제가 있거나 통과하지 못한 후보가 있거나 금액이 다르면 400 으로 거절한다.
- 후보의 `candidateId` 는 Python 이 보내지 않는다. Spring 이 저장할 때 `totalAmount` 오름차순으로 다시 놓고 `C1` · `C2` 를 붙인다. 첫 후보가 추천이다.
- `evidence`
  - `need`: 그 품목의 필요량 근거 (맥락 값 사본)
  - `dropped[]`: 검증에서 떨어져 뺀 후보 `{ supplierId, mallKey, productRef, code }`
  - `validation`: 통과한 마지막 검증 응답
  - `designatedCheck`: **Spring 이 저장할 때 채운다** (Python 은 보내지 않는다. 보내면 덮어쓰고, 자동 대안 제안이 아니면 지운다). 자동 대안 제안(`designated.outcome` = `OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE`)일 때만 이 작업의 주 거래처 지정 상품 조회 기록 `{ productName, price, inStock, expectedArrival, checkedAt }` (기록이 없으면 값마다 null). 화면이 대안을 찾은 이유를 보여 준다 (#615)
- `title` 은 200자, `summary` 는 500자 이내로 보냅니다 (Spring 저장 API 한도. 글자 수는 Spring 과 같게 이모지를 2자로 센다). 제목은 "{품목명} 발주"(품목명은 80자까지, 넘으면 끝을 `…`), 요약은 후보 수와 추천 이유를 한 줄로 씁니다. 대안 추천 받기 결과(단골 가게 · 쇼핑몰 주 거래처)는 화면이 주 거래처 줄(`C1`)에 "추천"을 붙이므로, 요약은 대안 첫 줄을 "추천"이라 하지 않고 "대안 중 가장 싼 곳: ○○ (배송비 포함)"이라고 씁니다.
- `generationContext.graphVersion` = `purchase-suggest/3`
- 저장은 검증 통과(`PENDING`)만 합니다. 쿠폰과 달리 보류(`NEEDS_FIX`) 제안을 만들지 않습니다.
- 승인(#400 · #463)은 고른 후보 하나를 승인 범위(`approved_scope`)에 넣고 `deliverBy` = 그 후보의 `expectedArrival`(늦게 승인한 만큼 미룸)로 채웁니다. 도착 예정일이 이미 지난 후보는 승인하지 않습니다 (409, [domain.md 발주 추천안 검토 · 승인](../../docs/rules/domain.md#발주-추천안-검토--승인)).

## 대안 추천 받기

사장님이 주 거래처 추천을 보고 "대안 추천 받기"를 누르면(`POST …/purchase-orders/suggestions/{id}/alternative-jobs`) 이 작업이 대신 살 다른 상품을 최대 2개 찾아 **기존 제안의 새 버전**을 만든다 (단골 가게는 제휴 쇼핑몰, 쇼핑몰 주 거래처는 그 쇼핑몰의 다른 상품과 제휴 쇼핑몰). 받을 수 있는 추천은 둘이다: 단골 가게(`MANUAL`) 추천(Spring 이 AI 없이 만든 "단골 가게 줄", #423)과 쇼핑몰 주 거래처의 지정 상품 추천(`designated.outcome = OK`). 자동 대안 제안(품절 · 가격 초과 · 도착 늦음)에는 이미 대안이 있어 받지 않는다. Spring 쪽 규칙은 [도메인 규칙 발주 제안](../../docs/rules/domain.md#발주-제안) 12.

| 항목 | 정한 것 |
|---|---|
| 작업 입력 `alternatives.input.json` | `{ suggestionId, baseVersion }`: 대안을 붙일 제안과 사장님이 본 버전. 그사이 제안이 바뀌었거나 결정됐으면 저장할 때 Spring 이 거절한다 |
| 맥락 | 지금 모양과 같다. `supplier` = 주 거래처(단골 가게면 `MANUAL`), `partnerMalls` = 찾을 제휴몰 |
| 찾는 방법 | 지정 상품은 다시 조회하지 않는다 (기준 추천에 있다). 단골 가게면 `partnerMalls` 에서만, 쇼핑몰 주 거래처면 주 거래처(지정 상품 제외) → `partnerMalls` 순서로 검색어(없으면 품목명)로 찾는다. 후보를 고르는 방법(LLM 선택기 · 다시 조회 · 쓸 수 있는 것 · 총비용 순)은 위와 같다. 최대 2개 |
| 계획 — 단골 가게 `validate.manual.request.json` | `designated` = `{ supplierId: 단골 가게, productRef: null, outcome: "MANUAL_SUPPLIER" }`. 후보의 `alternative` = `{ reason: "OWNER_REQUESTED", designatedProductRef: null }`. 단골 가게 거래처 자신은 후보가 될 수 없다 |
| 계획 — 쇼핑몰 주 거래처 `validate.alternatives.request.json` | `designated` = `{ supplierId: 주 거래처, productRef: 지정 상품, outcome: "OK" }`. 지정 상품 줄은 보내지 않고 **대안만** 보낸다. 후보의 `alternative` = `{ reason: "OWNER_REQUESTED", designatedProductRef: 지정 상품 }`. 주 거래처의 다른 상품은 대안이 될 수 있지만 지정 상품 자신은 안 된다 |
| 사유 | `OWNER_REQUESTED` = 사장님이 대안을 요청함. 확인된 사유 없이 대안을 찾는 경우는 이것뿐이다 |
| 검증에서 떨어지면 | 그 대안만 빼고 예비로 채우거나 통과한 대안만 저장한다. 다시 찾지 않는다 (지정 상품 재탐색으로 가지 않는다) |
| 새 버전 | Python 은 찾은 대안만 저장 요청에 담는다. Spring 이 기준 버전의 주 거래처 줄(단골 가게 줄 · 지정 상품 줄)을 첫 줄로 두고 대안을 붙여 새 버전을 만든다 (최대 3줄). 승인 범위가 버전에 묶이는 지금 규칙과 같다 |
| 후보 없음 | 쓸 수 있는 대안을 하나도 못 찾으면 새 버전을 만들지 않고 "넣을 후보 없음"(`NO_PLAN`)으로 끝낸다 |
