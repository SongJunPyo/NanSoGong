# 품목 단위 발주 제안 계약 초안 (#452 · #460)

> **초안입니다.** 지금 동작하는 계약은 [상위 README](../README.md)(거래처 단위)입니다. 이 폴더는 Python(#460)과 Spring(#463)이 모양을 맞추기 위한 초안이고, Java · Python 계약 테스트는 아직 이 폴더를 읽지 않습니다.
> 바꾸는 순서: ① 이 초안을 맞춘다 → ② Spring 구현(#463)과 **같은 PR**에서 이 예시를 상위 폴더로 옮기고 Java 계약 테스트를 바꾼다 → ③ Python 그래프(#460)를 새 모양으로 바꾼다. ②와 ③ 사이에 dev 발주 제안이 멈추지 않게, 머지 시점은 함께 정한다.

결정: [#452](https://github.com/SongJunPyo/NanSoGong/issues/452) (제안 단위 = 품목), [#457](https://github.com/SongJunPyo/NanSoGong/issues/457) (제휴 쇼핑몰 대안 최대 2개 · 주문 대기 · 주문서).

| 파일 | API | 지금 계약과 다른 점 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/purchase-context` 응답 | `items[]` → `item` 하나. `partnerMalls` 추가 |
| `lookup.request.json` · `search.request.json` | `POST /internal/ai-jobs/{jobId}/purchase-lookups` 요청 | `supplierId` · `mallKey` 로 조회할 쇼핑몰을 정한다 |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/purchase-plans/validate` 요청 | 계획 = 품목 하나의 `designated` + `candidates` |
| `validate.valid.response.json` · `validate.partial.response.json` | 위 API 응답 | 후보마다 통과 여부 · 문제 · 계산 |
| `suggestion.request.json` | `POST /internal/ai-jobs/{jobId}/suggestions` 요청 | payload = 품목 하나의 후보 목록. 업무 키 = 품목 기준 |

키 · 숫자 · 날짜 · `null` 규칙, 상품 조회 응답(실행기 결과 모양), 조회 결과를 다루는 방법, LLM 선택기 규칙은 [상위 README](../README.md)와 같습니다.

## 정한 것

| 항목 | 정한 것 |
|---|---|
| 한 작업의 범위 | **품목 하나 = 작업 하나 = 제안 하나.** 사장님이 재고 부족 알림에서 "발주 신청"을 누르면 그 품목으로 작업을 시작한다. 그 품목에 열린 제안이 있으면 새 작업을 만들지 않는다 (Spring) |
| 업무 키 | `purchase:store:{storeId}:item:{itemId}:{lastDecidedId}` (형식은 Spring 이 정한다) |
| 대상 | 주 거래처가 `API` · `BROWSER` 인 품목. 단골 가게(`MANUAL`)의 "대안 탐색"은 이 초안에 없다 (아래 미정) |
| 후보 | 지정 상품이 쓸 수 있으면(`OK`) 후보는 **지정 상품 하나**다 (대안을 찾지 않는다). 확인된 사유가 있으면 지정 상품은 후보에 넣지 않고, **같은 쇼핑몰 → 제휴 쇼핑몰** 순서로 찾은 대안을 **최대 2개** 넣는다 |
| 순위 | 총비용(`qty` × `unitPrice` + `shippingFee`) 오름차순. Python 이 조회 값으로 정렬해 검증을 보내고, 저장 때 Spring 이 계산한 `totalAmount` 로 다시 정렬한다. **첫 후보가 추천**이다. 같으면 같은 쇼핑몰 후보가 앞이다 |
| 승인 | 사장님이 후보 하나를 고른다. 품목마다 하나만 승인되므로 중복 승인이 없다. 승인 요청 모양(고른 후보 번호 등)은 Spring 이 정한다 (#463) |
| 계산 · 검사 | 지금처럼 Spring 이 `validate` 에서 다시 계산하고 조회 기록과 대조한다. 후보마다 따로 본다 |

## 맥락 `context.response.json`

| 키 | 뜻 |
|---|---|
| `supplier` | 그 품목의 주 거래처. 모양은 지금과 같다 |
| `partnerMalls[]` | 대안을 찾을 제휴 쇼핑몰 (서비스 설정값 `app.purchase.partner-malls`, #457). `mallKey` = 설정의 쇼핑몰 키, `supplierId` = 사장님이 그 쇼핑몰을 거래처로 등록했으면 그 번호, 아니면 `null`. 주 거래처와 같은 쇼핑몰은 넣지 않는다 |
| `item` | 그 품목. 칸은 지금 `items[]` 의 한 줄과 같다 |

## 조회 요청 `lookup.request.json` · `search.request.json`

- `supplierId` 와 `mallKey` 중 **하나만** 넣거나 둘 다 `null` 이다. 둘 다 `null` 이면 주 거래처다.
- 등록한 거래처는 `supplierId`, 거래처로 등록하지 않은 제휴 쇼핑몰은 `mallKey` 로 가리킨다.
- Spring 은 지금처럼 조회 결과를 검증 때 대조할 수 있게 남긴다. 대조 기준에 쇼핑몰(`supplierId` 또는 `mallKey`)이 들어간다.

## 계획 `validate.request.json`

| 키 | 뜻 |
|---|---|
| `itemId` | 이 작업의 품목. 다르면 Spring 이 거절한다 |
| `designated` | 지정 상품 확인 결과 `{ supplierId, productRef, outcome }`. `outcome` 은 지금 `evidence.checks` 의 `outcome` 과 같은 코드다 (`OK` · `OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `NO_DESIGNATED_PRODUCT` · `DESIGNATED_URL_ONLY` · `UNIT_UNKNOWN` · `OPTION_UNKNOWN` · `PRODUCT_DATA_INVALID`). 지정 상품이 없으면 `productRef` 가 `null` 이다 |
| `candidates[]` | 후보 1 ~ 2개. 칸은 지금 계획 줄(`items[]`)에서 `itemId` 를 빼고 `supplierId` · `mallKey` 를 더한 것이다. 후보의 쇼핑몰은 `supplierId` 와 `mallKey` 중 **정확히 하나**로 정한다 |

- 계획은 `outcome` 이 `OK` 이거나 대안 사유(`OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `NO_DESIGNATED_PRODUCT`)일 때만 보낸다. 그 밖의 결과면 후보를 만들지 않는다.
- `outcome` 이 `OK` 면 후보는 지정 상품 줄 하나(`alternative: null`)다.
- 대안 후보의 `alternative.reason` 은 `designated.outcome` 과, `alternative.designatedProductRef` 는 `designated.productRef` 와 같다. 다르면 Spring 이 거절한다.
- 같은 쇼핑몰의 같은 상품 · 옵션이 두 번 있으면 둘째 후보에 `DUPLICATE_PRODUCT` 를 붙인다.

## 검증 응답 `validate.*.response.json`

| 키 | 뜻 |
|---|---|
| `issues[]` | 계획 전체의 문제 (`ITEM_NOT_IN_JOB` · `SUPPLIER_MISMATCH` · 후보 수 초과 등). 하나라도 있으면 저장할 수 없다. Python 은 고치지 않고 작업을 실패로 끝낸다 |
| `candidates[]` | 요청 후보와 **같은 순서**로 `{ valid, issues[{ code, message }], calculated }`. `calculated` 는 계산할 수 있을 때만 `{ lineAmount, pricePerUnit, totalAmount }`, 아니면 `null`. 후보 문제 코드는 지금 계획 줄 코드와 같다 (`PRODUCT_MISMATCH` · `QTY_MISMATCH` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `SUBSTITUTE_NOT_ALLOWED` · `ALTERNATIVE_UNCONFIRMED` · `DUPLICATE_PRODUCT`) |
| `valid` | `issues` 가 비었고 통과한 후보가 하나 이상이면 `true` |

Python 이 떨어진 후보를 다루는 방법:

| 떨어진 코드 | Python 이 하는 일 |
|---|---|
| `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` (지정 상품 후보) | 확인된 사유다. 지정 상품을 후보에서 빼고 `designated.outcome` 을 그 코드로 바꾼 뒤 대안을 찾는다 |
| `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `SUBSTITUTE_NOT_ALLOWED` (대안 후보) | 그 후보만 뺀다. 이미 조회해 둔 다음 후보가 있으면 채워 넣는다 (다시 검색하지 않는다). `evidence.dropped` 에 남긴다 |
| 그 밖 (`QTY_MISMATCH` · `PRODUCT_MISMATCH` · `ALTERNATIVE_UNCONFIRMED` · 모르는 코드) | 고치지 않고 작업을 실패로 끝낸다 |

- **검증은 한 작업에 최대 3번**이다 (지금과 같다). 통과한 후보가 하나도 없으면 저장하지 않고 "넣을 후보 없음"(`NO_PLAN`)으로 끝낸다.
- 저장할 때는 통과한 후보만 넣는다.

## 제안 저장 `suggestion.request.json`

- `payload` = `{ itemId, designated, candidates[] }`. 후보 줄에 Spring 이 계산한 `lineAmount` · `totalAmount` 를 더하고 `totalAmount` 오름차순으로 둔다. 첫 후보가 추천이다.
- `evidence`
  - `need`: 그 품목의 필요량 근거 (맥락 값 사본)
  - `dropped[]`: 검증에서 떨어져 뺀 후보 `{ supplierId, mallKey, productRef, code }`
  - `validation`: 통과한 마지막 검증 응답
- `title` · `summary` 길이 한도는 지금과 같다. 제목은 "{품목명} 발주", 요약은 후보 수와 추천 이유를 한 줄로 쓴다.
- `generationContext.graphVersion` = `purchase-suggest/2`

## 미정 (Spring #463 과 정할 것)

- **주 거래처와 제휴 쇼핑몰이 같은 쇼핑몰일 때**: 거래처(`supplier`)와 제휴 쇼핑몰(`mallKey`)을 잇는 칸이 없다. 사장님이 제휴몰을 거래처로 등록했을 때 그 거래처가 어느 `mallKey` 인지 Spring 이 알아야 `partnerMalls` 에서 빼고 `supplierId` 를 채울 수 있다.
- **등록 안 된 제휴몰 후보를 승인할 때**: 거래처를 자동으로 만든다(`source = DISCOVERED`, #457). 만든 거래처를 그 `mallKey` 와 잇는 방법도 위와 같이 정해야 한다.
- **단골 가게 "대안 탐색"**: 단골 가게 제안은 Spring 이 만든다(#423). 사장님이 "대안 탐색"을 누르면 Python 작업이 제휴몰 후보를 찾아 붙이는데, 기존 제안의 새 버전으로 붙일지 · 작업 입력을 어떻게 줄지 정해야 한다.
- **승인 요청 모양**: 고른 후보를 가리키는 값 (후보 번호 또는 `productRef` + 쇼핑몰).
- **작업 실패 코드**: 지금처럼 `VALIDATION_FAILED` · `GENERATION_FAILED` 둘로 둘지.
