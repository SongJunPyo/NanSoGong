# 실행기 명령 · 결과 계약 (#38 · #459)

실행기는 우리 서버(dev EC2)에서 Playwright로 쇼핑몰 화면을 조작하는 프로그램입니다 ([#457](https://github.com/SongJunPyo/NanSoGong/issues/457)). Spring이 명령을 보내고, 실행기는 받았음만 바로 답한 뒤 끝나면 결과를 Spring에 보냅니다. 이 폴더는 주고받는 **메시지 모양**을 정합니다.

**실행기는 결제하지 않습니다.** 주문서까지만 만들고(`CREATE_CHECKOUT`), 사장님이 주문서 링크로 쇼핑몰 화면에서 직접 결제합니다. 결제는 주문 내역(`LIST_ORDERS`)에서 주문서 번호(`checkoutId`)로 확인합니다.

Python(`ai/tests/test_executor_models.py`)이 이 파일들로 모양을 검증합니다. 예시를 모델로 읽은 뒤 다시 내보낸 결과가 예시와 완전히 같아야 통과합니다. Spring 은 `PurchaseCheckoutCommandsTest` 가 `command.create-checkout.json`(명령 키 모양) · `result.create-checkout.succeeded.json` · `result.list-orders.paid.json`(결과 읽기)을 읽습니다 (#408). 칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고칩니다.

| 파일 | 내용 | Python 타입 |
|---|---|---|
| `command.lookup-product.json` | 상품 조회 명령 | `LookupProductCommand` |
| `command.create-checkout.json` | 주문서 만들기 명령 (승인 2개가 모인 주문 대기) | `CreateCheckoutCommand` |
| `result.lookup-product.succeeded.json` | 상품 조회 성공 | `LookupProductResult` |
| `result.create-checkout.succeeded.json` | 주문서 만듦 (품절 1줄은 빠짐) | `CreateCheckoutResult` |
| `result.list-orders.paid.json` | 주문 내역: 주문서로 결제된 주문 | `ListOrdersResult` |
| `result.list-orders.needs-auth.json` | 주문 내역 조회 중 세션 만료 | `ListOrdersResult` |

## 흐름

1. Python 그래프가 명령을 만든다.
2. Spring이 승인 · 현재 조건 · 실행 ID를 검증한 뒤 실행기에 보낸다 ([AI 규칙 도구 권한 · 승인](../../docs/rules/ai.md#도구-권한--승인)).
3. 실행기가 처리하고 결과를 Spring에 보고한다. Spring이 결과를 기록하고 Python에 전달한다. 주고받는 경로 · 응답 코드는 [주고받기](#주고받기)에 있다.
4. 주문서를 만들면 Spring이 사장님에게 주문서 링크를 보낸다. 사장님이 쇼핑몰 화면에서 결제하면 Spring이 `LIST_ORDERS` 로 결제를 확인한다.

- 이 폴더는 Spring ↔ 실행기 사이만 다룬다. AI 워커가 명령 번호 · 토큰을 받는 방법은 [브라우저 도구 계약](../browser-tools/README.md#흐름)에 있다.
- 주문서 AI 작업이 Spring 에서 받는 것(작업 입력 · 명령 토큰)은 [주문서 AI 작업 계약](../purchase-execute/README.md)에 있습니다 (#408). 명령은 Spring 이 만들고 보낸다 (AI 가 명령을 요청하지 않는다).
- 배송지 · 주문자명 · 로그인 세션 · 쿠키 · 결제 인증값은 이 메시지에 넣지 않는다 ([AI 규칙 인증 · 입력 데이터](../../docs/rules/ai.md#인증--입력-데이터)).

## 공통

- 키는 camelCase입니다. 값이 없을 수 있는 칸도 키는 항상 있고, 값이 `null`입니다.
- 실행기는 명령의 `storeId` 매장 것만 처리합니다 (그 매장의 쇼핑몰 계정 · 주문 내역). 결과의 `storeId`는 명령과 같습니다. 다른 매장의 주문을 결과 근거로 쓰지 않습니다.
- 금액은 원 단위 정수입니다. 시각은 오프셋이 있는 ISO 8601입니다.
- 수량 · 금액 · ID는 **JSON 정수만** 받습니다. `"2"` · `true` · `2.0`은 바꿔 읽지 않고 거절합니다 (주문 수량을 짐작하지 않기 위해).
- 상품 · 검색 · 주문의 `data` 모양은 [목업 쇼핑몰](../../mock/README.md#목업-쇼핑몰) 응답과 같습니다. Python 테스트가 목업 응답 본문을 그대로 `data` 모델로 읽어서 확인합니다. 주문서는 목업에 없습니다.
- 모르는 칸은 지금은 무시합니다. 예시 JSON에 모델에 없는 칸을 넣으면 계약 테스트가 실패합니다.

## 주고받기

(#408) 명령 · 결과 모두 그 명령의 **명령 전용 토큰**(`X-Command-Token`)으로 인증합니다. 실행기에는 `INTERNAL_API_TOKEN` · `AI_SERVICE_TOKEN` 같은 공용 비밀값을 두지 않습니다.

- 토큰은 Spring 이 명령마다 발급하고, 명령 `expiresAt` + 10분까지 유효합니다. 그 명령 · 그 매장 · 그 쇼핑몰에만 씁니다.
- Spring 은 명령을 트랜잭션 밖에서 보냅니다. 실행기가 `202` 를 답하기 전에 Spring 의 mall-session 을 부르기 때문입니다 (아래 1).

### 명령 받기 (Spring → 실행기)

`POST {실행기}/commands`, 헤더 `X-Command-Token`, 본문은 [명령](#명령) 그대로.

실행기는 `202` 를 답하기 전에 받은 토큰으로 `GET /executor/commands/{commandId}/mall-session` 을 불러 진짜 명령인지 확인합니다 ([쇼핑몰 연결 계약](../mall-connect/README.md#실행기-api-spring-이-제공)). 차례는 다음과 같습니다.

1. 본문이 명령 모양이 아니다 → `400 INVALID_COMMAND`. 토큰 헤더가 없다 → `401 INVALID_COMMAND_TOKEN`
2. mall-session 이 `401` → `401 INVALID_COMMAND_TOKEN` (가짜 명령)
3. mall-session 이 `200` 인데 `commandId` · `commandStoreId` · `commandType` · `commandExpiresAt` 이 본문의 `commandId` · `storeId` · `type` · `expiresAt` 과 다르다 → `401 INVALID_COMMAND_TOKEN`
4. mall-session 이 `409 COMMAND_FINISHED` (Spring 이 이미 결과를 받음) → `202`, 아무것도 하지 않는다
5. mall-session 에 연결하지 못함 · 그 밖의 응답 → `503 SPRING_UNAVAILABLE` (확인하지 못했다)
6. 같은 `commandId` 를 처리 중이다 → `202`, 새로 시작하지 않는다
7. 다른 명령을 처리 중이다 → `409 EXECUTOR_BUSY` (한 번에 브라우저 하나)
8. 실행기가 기억하는 같은 `commandId` 에 다른 내용(품목 등)이 왔다 → `400 COMMAND_CONFLICT`
9. 그 밖 → `202` 를 답하고 처리한다. 다만 `expiresAt` 이 지났으면 처리하지 않고 `FAILED` · `EXPIRED` 를, 그렇지 않고 mall-session 이 `409 MALL_AUTH_REQUIRED` · `MALL_SESSION_EXPIRED` 였으면 `NEEDS_AUTH` 를 결과로 보낸다 (브라우저를 띄우지 않는다)

`202` 는 본문이 없고, 오류 본문은 `{ code, message }` 입니다.

처리 중 결과 (뒤에서. 끝나면 [결과 보고](#결과-보고-실행기--spring))
- 연결 토큰으로 쇼핑몰에 로그인하지 못함 → `NEEDS_AUTH` · `SESSION_EXPIRED` (쇼핑몰 화면 오류면 `FAILED` · `LOOKUP_ERROR`)
- AI 워커가 브라우저 도구로 조작하는 명령은 [시간 상한](../browser-tools/README.md#상한)이 지나면 워커가 오지 않거나 멈춰도 `FAILED` · `STEP_LIMIT` 로 끝낸다
- 예상하지 못한 오류(브라우저가 죽음 등) → `FAILED` · `LOOKUP_ERROR`

Spring 이 다시 보내는 기준:

| 실행기 응답 | Spring |
|---|---|
| 연결 실패 · `5xx` · `409 EXECUTOR_BUSY` | `expiresAt` 전까지 30초 간격으로 다시 보낸다 |
| `400` · `401` | 다시 보내지 않는다. 실행 `FAILED` |
| `202` 를 받았는데 결과 없이 `expiresAt` 1분 전이 됨 | 같은 `commandId` 로 한 번 다시 보낸다 ([같은 명령 재전송](#같은-명령-재전송)) |

### 결과 보고 (실행기 → Spring)

`POST /executor/commands/{commandId}/result`, 헤더 `X-Command-Token`, 본문은 [결과](#결과) 그대로.

| Spring 응답 | 뜻 | 실행기 |
|---|---|---|
| `200` | 반영함. 같은 결과를 다시 보내도 `200` | 끝 |
| `400 VALIDATION_ERROR` | 계약과 모양이 다름 | 다시 보내지 않는다 |
| `401 INVALID_COMMAND_TOKEN` | 토큰이 없거나 틀림 · 만료 | 다시 보내지 않는다 |
| `409 RESULT_CONFLICT` | 이 명령에 이미 다른 결과(`status` · `errorCode` · `data` 중 하나라도 다름)가 와 있음 | 다시 보내지 않는다 |
| `5xx` · `408` · `429` · 연결 실패 | — | 5초부터 두 배씩(최대 60초) 간격을 늘려 토큰 만료 10초 전까지 다시 보낸다 |

- Spring 은 결과를 받아도 토큰을 지우지 않고 "결과 받음"으로 표시합니다. 그 뒤 mall-session 은 `409 COMMAND_FINISHED` 이고, 같은 결과 재전송은 `200` 입니다.
- 실행기가 다시 보내는 결과는 처음과 같은 내용입니다.

## 명령

공통 칸: `commandId`(UUID) · `storeId` · `type` · `issuedAt` · `expiresAt` · `payload`

| `type` | `payload` | 뜻 |
|---|---|---|
| `LOOKUP_PRODUCT` | `{ productId }` | 상품 하나 조회 (주 거래처 지정 상품 확인). AI가 브라우저로 연다 |
| `SEARCH_PRODUCTS` | `{ keyword }` (1 ~ 100자) | 대안 검색. AI가 브라우저로 찾는다 |
| `LIST_ORDERS` | `{ orderedFrom }` | 이 시각 이후 주문 내역 조회 (결제 확인). 고정 코드로 읽는다 |
| `CREATE_CHECKOUT` | `{ executionId, items[{ approvalId, productId, optionId, optionName, qty, sellerName, deliverBy }], maxTotalAmount }` | **주문서 만들기.** 승인된 실행에만 발급한다. 결제는 하지 않는다 |

- `expiresAt`은 `issuedAt`보다 뒤여야 합니다. 이 시각이 지난 명령은 실행기가 처리하지 않고 `FAILED` · `EXPIRED`로 돌려줍니다. 오래된 명령을 늦게 실행하지 않기 위해서입니다.
- `CREATE_CHECKOUT`
  - `items`는 1줄 이상입니다. `qty`는 1 이상 정수이고, 같은 상품 · 옵션은 한 번만 넣습니다.
  - 쇼핑몰별 주문 대기에 여러 승인이 모이므로, 줄마다 그 품목을 허락한 승인(`approvalId`)을 넣습니다.
  - `optionName` 은 옵션의 화면 이름(예: `홀빈`)입니다 (1 ~ 100자). 쇼핑몰 화면에는 옵션 번호가 보이지 않아서, AI 가 화면에서 옵션을 고를 때 씁니다 ([브라우저 도구 계약](../browser-tools/README.md)). 주문서 대조는 지금처럼 `optionId` 로 합니다. Spring 은 상품 조회 결과(`options[].optionName`)의 이름을 승인 범위에 함께 두었다가 채웁니다 (#408).
  - 품목마다 승인한 판매자(`sellerName`)와 도착 기한(`deliverBy`, `YYYY-MM-DD` 한국 날짜)을 넣습니다. Spring이 검증한 뒤 명령 전달 사이에 바뀔 수 있어서, 실행기는 **주문서를 만든 뒤** 담은 품목(재고 있음)마다 주문서와 다시 비교합니다. 판매자가 다르거나 도착 예정일이 `deliverBy`보다 늦으면 주문서를 보내지 않고 `FAILED` · `SCOPE_MISMATCH`로 돌려줍니다. 품절이라 담지 않은 품목은 비교하지 않습니다 (그 품목 때문에 다른 품목까지 막지 않게).
  - 가정: 판매자는 이름으로 구분하고, 앞뒤 공백을 뺀 이름이 같아야 합니다 (목업 쇼핑몰에 판매자 ID가 없음).
  - `deliverBy`는 승인할 때 본 도착 예정일을 상한으로 씁니다. Spring이 승인 범위(`approved_scope`)의 품목별 `deliverBy`로 채웁니다.
  - `maxTotalAmount`는 주문 대기에 모인 후보 금액(각자 단독 배송비 포함)의 합이고, 1 이상입니다. 함께 사면 배송비가 줄어들기만 하므로 정상 주문서를 막지 않습니다. 주문서의 최종 금액이 이 값을 넘거나 품목이 다르면 `FAILED` · `SCOPE_MISMATCH`로 돌려줍니다.
  - 실행기는 `items`에 있는 상품 · 옵션 · 수량만 주문서에 담습니다. 승인되지 않은 상품이 주문서에 있으면 범위가 다른 것으로 봅니다 ([도메인 규칙 발주 · 구매](../../docs/rules/domain.md#발주--구매)).
  - 대조는 실행기 고정 코드(`ai/executor/scope_check.py`)가 하고, 모르는 것은 통과시키지 않습니다. 다음도 `FAILED` · `SCOPE_MISMATCH`입니다.
    - 담긴 품목의 수량이 다르다 (많아도 적어도). 같은 상품 · 옵션 줄이 두 번 있다.
    - 담긴 품목의 도착 예정일을 읽지 못했다.
    - `items`의 품목이 주문서에 없는데 실행기가 품절을 확인하지 못했다 (AI가 빠뜨린 품목을 품절로 보고하지 않는다).
    - 담긴 품목이 하나도 없다 (모두 품절인 경우 포함).
- 조회 명령의 `payload`에 주문서 내용을 실을 수 없습니다. `type`마다 `payload` 모양이 정해져 있습니다.

### 같은 명령 재전송

Spring이 연결 문제 등으로 같은 `commandId`를 다시 보낼 수 있습니다. 실행기는 다음처럼 처리합니다.

| 명령 · 처음 결과 | 다시 오면 |
|---|---|
| 아직 처리 중 | `202` 로 답하고 새로 시작하지 않는다 |
| 조회 (`LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` · `LIST_ORDERS`) | 매번 새로 처리한다. 조회는 다시 해도 문제가 없다 |
| `CREATE_CHECKOUT` · 처음이 `SUCCEEDED` | **새로 만들지 않고 같은 주문서를 돌려준다** (사장님에게 링크가 둘 가지 않게) |
| `CREATE_CHECKOUT` · 처음이 실패 · 인증 대기 | 다시 처리한다. 주문서를 만들지 않았다 |

- Spring 이 결과를 이미 받은 명령은 mall-session 이 `409 COMMAND_FINISHED` 라서 다시 처리하지 않습니다 ([명령 받기](#명령-받기-spring--실행기) 4).
- 같은 `commandId`에 다른 내용(품목 · 금액 등)을 실어 보내지 않습니다. 새 주문서는 새 `commandId`입니다.
- 같은 쇼핑몰 계정으로 새 주문서를 만들면, 쇼핑몰은 그 계정의 결제되지 않은 이전 주문서를 만료시킵니다 (두 링크를 모두 결제하지 않게). 쇼핑몰은 `executionId` 를 모르므로 계정 기준이고, 매장 · 쇼핑몰마다 열린 주문 대기가 하나라 계정당 하나면 충분합니다. 결제 화면까지 간 결제 대기 주문도 만료되고 그 주문은 결제 취소로 바뀌며, 결제 취소한 주문은 주문 내역 결과(`LIST_ORDERS`)에 나오지 않습니다 (#516).
- Python 테스트용 가짜 실행기(`ai/tests/fake_executor.py`)가 이 규칙대로 동작합니다. 사장님 결제는 `pay()` 로 흉내 냅니다.

## 결과

공통 칸: `commandId`(처리한 명령) · `storeId` · `type`(명령과 같음) · `status` · `errorCode` · `finishedAt` · `data`

| `status` | `errorCode` | `data` | 뜻 · Python이 할 일 |
|---|---|---|---|
| `SUCCEEDED` | `null` | 있음 | 처리 완료 |
| `NEEDS_AUTH` | `AUTH_REQUIRED` · `SESSION_EXPIRED` | `null` | 로그인이 필요하다. **거래 불가가 아니다.** 작업은 기다리지 않고 끝난다. 사장님이 쇼핑몰을 다시 연결한 뒤 다시 시작한다 (재개하지 않는다, [AI 규칙 상태 저장 · 재개](../../docs/rules/ai.md#상태-저장--재개)) |
| `FAILED` | `LOOKUP_ERROR` · `PRODUCT_NOT_FOUND` · `SCOPE_MISMATCH` · `EXPIRED` · `STEP_LIMIT` | `null` | 확실히 처리하지 못했고 주문서도 만들지 않았다. `SCOPE_MISMATCH`는 주문서의 금액 · 품목 · 옵션 · 판매자 · 도착일이 승인 범위와 달라 보내지 않은 것이다 (다시 승인받는다). `LOOKUP_ERROR`는 품절이 아니므로 나중에 다시 조회한다. `STEP_LIMIT`은 AI 조작이 행동 횟수 · 시간 상한을 넘겨 멈춘 것이다 |

- **결과 불명(`UNKNOWN`)은 없습니다.** 실행기는 결제하지 않으므로, 응답이 끊겨도 돈이 나갔는지 모르는 경우가 없습니다. 주문서 만들기 응답이 끊기면 다시 만들면 됩니다 (이전 주문서는 만료된다).

명령마다 올 수 있는 `errorCode`:

| 명령 | `errorCode` |
|---|---|
| 모든 명령 | `AUTH_REQUIRED` · `SESSION_EXPIRED` · `LOOKUP_ERROR` · `EXPIRED` |
| `LOOKUP_PRODUCT` | + `PRODUCT_NOT_FOUND` · `STEP_LIMIT` |
| `SEARCH_PRODUCTS` | + `STEP_LIMIT` (검색 결과 0건은 실패가 아니라 빈 목록) |
| `LIST_ORDERS` | 추가 없음 (주문 내역 0건은 실패가 아니라 빈 목록) |
| `CREATE_CHECKOUT` | + `PRODUCT_NOT_FOUND` · `SCOPE_MISMATCH` · `STEP_LIMIT` |

- **품절은 실패가 아닙니다.** `LOOKUP_PRODUCT`가 `SUCCEEDED`이고 `data.inStock`이 `false`입니다. 그래서 로그인 문제(`NEEDS_AUTH`), 조회 오류(`FAILED` · `LOOKUP_ERROR`)와 구분됩니다.
- **주문서의 품절 줄**은 `SUCCEEDED` 안에서 `EXCLUDED` 로 표시합니다. 담긴 줄만 주문서에 들어가고, 빠진 품목은 다시 제안합니다. 하나도 담지 못했으면 주문서를 보내지 않고 `FAILED` · `SCOPE_MISMATCH`입니다.
- **결제 확인**: `LIST_ORDERS` 결과에서 `checkoutId`가 같은 주문을 찾습니다. `paymentStatus`가 `PAID`일 때만 결제 완료입니다. 주문번호가 있어도 `PENDING`이면 결제 완료로 보지 않습니다.
- `paidAmount`는 `paymentStatus`가 `PAID`일 때만 있고(0 이상), 그 밖에는 `null`입니다.

## data 모양

| 명령 | `data` |
|---|---|
| `LOOKUP_PRODUCT` | `{ productId, name, sellerName, options[{ optionId, optionName }], packQty, packUnit, price, shippingFee, expectedDeliveryDate, inStock }` |
| `SEARCH_PRODUCTS` | `{ keyword, products[{ productId, name, sellerName, price, shippingFee, inStock }] }` |
| `LIST_ORDERS` | `{ orders[주문] }` |
| `CREATE_CHECKOUT` | 주문서 |

주문서: `{ checkoutId, checkoutUrl, checkoutExpiresAt, totalAmount, shippingFee, items[{ productId, optionId, qty, status, reason }] }`

| 칸 | 값 |
|---|---|
| `checkoutUrl` | 사장님에게 보낼 주문서 링크 (http · https). 실행기가 받은 그대로 돌려준다 |
| `checkoutExpiresAt` | 이 시각이 지나면 결제할 수 없다 |
| `totalAmount` | 주문서 최종 금액 (담긴 상품 + 배송비) |
| 품목 `status` | `INCLUDED`(담김) · `EXCLUDED`(담지 못함). `INCLUDED`가 하나 이상 있다 |
| 품목 `reason` | `EXCLUDED`일 때만 있고 반드시 있음 (예: `OUT_OF_STOCK`) |

- 주문서 화면의 주문자명 · 배송지는 담지 않습니다. 금액 · 품목만 보냅니다.

주문: `{ orderNo, checkoutId, orderStatus, paymentStatus, deliveryStatus, orderedAt, paidAmount, items[{ productId, optionId, qty, status, reason }] }`

| 칸 | 값 |
|---|---|
| `checkoutId` | 이 주문을 만든 주문서. 주문서로 결제한 주문만 있고, 그 밖에는 `null` (목업 쇼핑몰 주문에는 칸이 없어 `null`로 읽습니다) |
| `orderStatus` | `ORDERED`(품목이 1개 이상이고 모두 `ORDERED`) · `PARTIALLY_ORDERED`(`ORDERED`와 `FAILED`가 섞임) · `PROCESSING`(처리 중, 품목이 비어 있을 수 있음) |
| `paymentStatus` | `PAID` · `PENDING` |
| `deliveryStatus` | `PREPARING` · `SHIPPED` · `DELIVERED` · `null` |
| 품목 `status` | `ORDERED` · `FAILED` |
| 품목 `reason` | `FAILED`일 때만 있고 반드시 있음 (예: `OUT_OF_STOCK`). 쇼핑몰은 주문된 품목에 이 칸을 빼고 보내므로, 빠지면 `null`로 읽습니다 |

상품의 `expectedDeliveryDate`는 재고가 있을 때(`inStock: true`)만 있고, 그때는 반드시 있습니다. 품절이면 `null`입니다.

주문 접수 · 결제 · 배송을 다른 칸으로 나눕니다 ([도메인 규칙 주문 · 결제 · 입고 결과](../../docs/rules/domain.md#주문--결제--입고-결과)). 값 목록은 목업 쇼핑몰 기준이고, 데모 쇼핑몰을 붙이면서 늘어날 수 있습니다.
