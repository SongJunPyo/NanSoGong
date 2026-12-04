# 실행기 명령 · 결과 계약 초안 (#38)

실행기는 사장님 기기에서 쇼핑몰을 실제로 조작하는 프로그램입니다. 실행기 형태와 명령 전달 방식(웹소켓 · 폴링 등)은 **미정**입니다 ([아키텍처 미정 사항](../../docs/rules/architecture.md#미정-사항)). 이 폴더는 주고받는 **메시지 모양만** 정한 초안입니다. 실행기를 설계할 때 담당이 이 계약을 이어받아 확정합니다.

Python(`ai/tests/test_executor_models.py`)이 이 파일들로 모양을 검증합니다. 예시를 모델로 읽은 뒤 다시 내보낸 결과가 예시와 완전히 같아야 통과합니다. Spring 쪽 계약 테스트는 실행기 명령 발급을 만들 때 같은 파일을 읽게 합니다. 칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고칩니다.

| 파일 | 내용 | Python 타입 |
|---|---|---|
| `command.lookup-product.json` | 상품 조회 명령 | `LookupProductCommand` |
| `command.place-order.json` | 최종 주문 명령 | `PlaceOrderCommand` |
| `result.lookup-product.succeeded.json` | 상품 조회 성공 | `LookupProductResult` |
| `result.list-orders.needs-auth.json` | 주문 내역 조회 중 세션 만료 | `ListOrdersResult` |
| `result.place-order.partial.json` | 일부 품목만 주문됨 | `PlaceOrderResult` |
| `result.place-order.unknown.json` | 주문 뒤 응답 유실 | `PlaceOrderResult` |

## 흐름

1. Python 그래프가 명령을 만든다.
2. Spring이 승인 · 현재 조건 · 실행 ID를 검증한 뒤 실행기에 발급한다 ([AI 규칙 도구 권한 · 승인](../../docs/rules/ai.md#도구-권한--승인)).
3. 실행기가 처리하고 결과를 Spring에 보고한다. Spring이 결과를 기록하고 Python에 전달한다.

- 가정: Python ↔ Spring 사이 API(명령 요청 · 결과 전달)의 모양은 발주 실행(#40)의 Spring 요청 이슈에서 정한다. 이 폴더는 실행기가 받는 명령과 보내는 결과만 다룬다.
- 배송지 · 로그인 세션 · 쿠키 · 결제 인증값은 이 메시지에 넣지 않는다. 배송지 등 실행에 필요한 값의 전달 방식은 실행기 설계 때 정한다 ([AI 규칙 인증 · 입력 데이터](../../docs/rules/ai.md#인증--입력-데이터)).

## 공통

- 키는 camelCase입니다. 값이 없을 수 있는 칸도 키는 항상 있고, 값이 `null`입니다.
- 실행기는 명령의 `storeId` 매장 것만 처리합니다 (그 매장의 쇼핑몰 계정 · 주문 내역). 결과의 `storeId`는 명령과 같습니다. 다른 매장의 주문을 결과 근거로 쓰지 않습니다.
- 금액은 원 단위 정수입니다. 시각은 오프셋이 있는 ISO 8601입니다.
- 수량 · 금액 · ID는 **JSON 정수만** 받습니다. `"2"` · `true` · `2.0`은 바꿔 읽지 않고 거절합니다 (주문 수량을 짐작하지 않기 위해).
- 결과 `data`의 모양은 [목업 쇼핑몰](../../mock/README.md#목업-쇼핑몰) 응답과 같습니다. Python 테스트가 목업 응답 본문을 그대로 `data` 모델로 읽어서 확인합니다.
- 모르는 칸은 지금은 무시합니다. 예시 JSON에 모델에 없는 칸을 넣으면 계약 테스트가 실패합니다.

## 명령

공통 칸: `commandId`(UUID) · `storeId` · `type` · `issuedAt` · `expiresAt` · `payload`

| `type` | `payload` | 뜻 |
|---|---|---|
| `LOOKUP_PRODUCT` | `{ productId }` | 상품 하나 조회 (주 거래처 지정 상품 확인) |
| `SEARCH_PRODUCTS` | `{ keyword }` (1 ~ 100자) | 대안 검색 |
| `LIST_ORDERS` | `{ orderedFrom }` | 이 시각 이후 주문 내역 조회 (중복 주문 확인 · 결과 확인) |
| `PLACE_ORDER` | `{ executionId, approvalId, items[{ productId, optionId, qty, sellerName, deliverBy }], maxTotalAmount }` | **최종 주문.** 승인된 실행에만 발급한다 |

- `expiresAt`은 `issuedAt`보다 뒤여야 합니다. 이 시각이 지난 명령은 실행기가 처리하지 않고 `FAILED` · `EXPIRED`로 돌려줍니다. 재연결 직후에 오래된 명령을 바로 실행하지 않기 위해서입니다.
- `PLACE_ORDER`
  - `items`는 1줄 이상입니다. `qty`는 1 이상 정수이고, 같은 상품 · 옵션은 한 번만 넣습니다.
  - 품목마다 승인한 판매자(`sellerName`)와 도착 기한(`deliverBy`, `YYYY-MM-DD` 한국 날짜)을 넣습니다. Spring이 검증한 뒤 로그인 대기 · 명령 전달 사이에 바뀔 수 있어서, 실행기는 **주문 직전에** 주문할 품목(재고 있음)마다 주문서와 다시 비교합니다. 판매자가 다르거나 도착 예정일이 `deliverBy`보다 늦으면 주문하지 않고 `FAILED` · `SCOPE_MISMATCH`로 돌려줍니다. 품절이라 주문하지 않는 품목은 비교하지 않습니다 (그 품목 때문에 다른 품목 주문까지 막지 않게).
  - 가정: 판매자는 이름으로 구분하고, 앞뒤 공백을 뺀 이름이 같아야 합니다 (목업 쇼핑몰에 판매자 ID가 없음). 실제 쇼핑몰에서 판매자 ID를 얻을 수 있으면 바꿉니다.
  - `deliverBy`는 승인할 때 본 도착 예정일을 상한으로 씁니다. Spring이 승인 범위(`approved_scope`)의 품목별 `deliverBy`(= 추천안 그 줄의 `expectedArrival`, #400)로 채웁니다. 도착 예정일이 이미 지난 추천안은 승인하지 않습니다.
  - `maxTotalAmount`는 승인한 최종 금액(상품 + 배송비)이고, 1 이상입니다. 실행기는 주문서의 최종 금액이 이 값을 넘거나 품목이 다르면 주문하지 않고 `FAILED` · `SCOPE_MISMATCH`로 돌려줍니다.
  - 실행기는 `items`에 있는 상품 · 옵션 · 수량만 주문합니다. 장바구니에 있던 다른 상품은 함께 결제하지 않습니다 ([도메인 규칙 발주 · 구매](../../docs/rules/domain.md#발주--구매)).
- 조회 명령의 `payload`에 주문 내용을 실을 수 없습니다. `type`마다 `payload` 모양이 정해져 있습니다.

### 같은 명령 재전송

Spring이 연결 문제 등으로 같은 `commandId`를 다시 보낼 수 있습니다. 실행기는 다음처럼 처리합니다.

| 명령 · 처음 결과 | 다시 오면 |
|---|---|
| 조회 (`LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` · `LIST_ORDERS`) | 매번 새로 처리한다. 조회는 다시 해도 문제가 없다 |
| `PLACE_ORDER` · 처음이 `NEEDS_AUTH` 또는 `LOOKUP_ERROR` | 다시 처리한다. 주문이 나가지 않았다 |
| `PLACE_ORDER` · 그 밖의 결과 (성공 · `UNKNOWN` · `SCOPE_MISMATCH` · `PRODUCT_NOT_FOUND` · `EXPIRED`) | **다시 주문하지 않고 처음 결과를 돌려준다** (중복 주문 방지) |

- 같은 `commandId`에 다른 내용(품목 · 금액 등)을 실어 보내지 않습니다. 새 주문은 새 `commandId`입니다.
- 쇼핑몰 자체는 중복 주문을 막아 주지 않습니다. 이 규칙은 실행기가 같은 명령을 두 번 실행하지 않게 할 뿐이므로, 결과가 불명확하면 여전히 `LIST_ORDERS`부터 확인합니다.
- Python 테스트용 가짜 실행기(`ai/tests/fake_executor.py`)가 이 규칙대로 동작합니다.

## 결과

공통 칸: `commandId`(처리한 명령) · `storeId` · `type`(명령과 같음) · `status` · `errorCode` · `finishedAt` · `data`

| `status` | `errorCode` | `data` | 뜻 · Python이 할 일 |
|---|---|---|---|
| `SUCCEEDED` | `null` | 있음 | 처리 완료 |
| `NEEDS_AUTH` | `AUTH_REQUIRED` · `SESSION_EXPIRED` | `null` | 로그인이 필요하다. **거래 불가가 아니다.** 재인증을 기다린다 |
| `FAILED` | `LOOKUP_ERROR` · `PRODUCT_NOT_FOUND` · `SCOPE_MISMATCH` · `EXPIRED` | `null` | 확실히 처리하지 못했고 주문도 나가지 않았다. `SCOPE_MISMATCH`는 주문서의 금액 · 품목 · 옵션 · 판매자 · 도착일이 승인 범위와 달라 주문하지 않은 것이다 (다시 승인받는다). `LOOKUP_ERROR`는 품절이 아니므로 나중에 다시 조회한다 |
| `UNKNOWN` | `RESPONSE_LOST` · `PAYMENT_PENDING` | `RESPONSE_LOST`면 `null`, `PAYMENT_PENDING`이면 결제가 확인되지 않은 주문 | 결과 불명 (**`PLACE_ORDER`에만**). 주문이 나갔을 수 있다. `CHECKING`으로 두고 `LIST_ORDERS`부터 조회한다. 재주문하지 않는다 |

명령마다 올 수 있는 `errorCode`:

| 명령 | `errorCode` |
|---|---|
| 모든 명령 | `AUTH_REQUIRED` · `SESSION_EXPIRED` · `LOOKUP_ERROR` · `EXPIRED` |
| `LOOKUP_PRODUCT` | + `PRODUCT_NOT_FOUND` |
| `SEARCH_PRODUCTS` · `LIST_ORDERS` | 추가 없음 (검색 결과 · 주문 내역 0건은 실패가 아니라 빈 목록) |
| `PLACE_ORDER` | + `PRODUCT_NOT_FOUND` · `SCOPE_MISMATCH` · `RESPONSE_LOST` · `PAYMENT_PENDING` |

- **품절은 실패가 아닙니다.** `LOOKUP_PRODUCT`가 `SUCCEEDED`이고 `data.inStock`이 `false`입니다. 그래서 로그인 문제(`NEEDS_AUTH`), 조회 오류(`FAILED` · `LOOKUP_ERROR`)와 구분됩니다.
- **부분 주문**은 `SUCCEEDED`입니다. `data.orderStatus`가 `PARTIALLY_ORDERED`이고, 품목별 `status`(`ORDERED` · `FAILED`)와 `reason`을 봅니다. 성공한 품목은 그대로 두고 실패한 품목만 다시 처리합니다.
- `PLACE_ORDER`가 `SUCCEEDED`이려면 `paymentStatus`가 `PAID`여야 하고, `orderStatus`가 `PROCESSING`이 아니어야 합니다. 주문번호만 있고 결제가 확인되지 않았으면 `UNKNOWN` · `PAYMENT_PENDING`입니다. 반대로 결제가 확인된 주문은 `PAYMENT_PENDING`으로 보내지 않습니다.
- `paidAmount`는 `paymentStatus`가 `PAID`일 때만 있고(0 이상), 그 밖에는 `null`입니다.
- 조회 명령의 응답이 끊기면 `UNKNOWN`이 아니라 `FAILED` · `LOOKUP_ERROR`입니다. 조회는 다시 해도 문제가 없기 때문입니다.

## data 모양

| 명령 | `data` |
|---|---|
| `LOOKUP_PRODUCT` | `{ productId, name, sellerName, options[{ optionId, optionName }], packQty, packUnit, price, shippingFee, expectedDeliveryDate, inStock }` |
| `SEARCH_PRODUCTS` | `{ keyword, products[{ productId, name, sellerName, price, shippingFee, inStock }] }` |
| `LIST_ORDERS` | `{ orders[주문] }` |
| `PLACE_ORDER` | 주문 |

주문: `{ orderNo, orderStatus, paymentStatus, deliveryStatus, orderedAt, paidAmount, items[{ productId, optionId, qty, status, reason }] }`

| 칸 | 값 |
|---|---|
| `orderStatus` | `ORDERED`(품목이 1개 이상이고 모두 `ORDERED`) · `PARTIALLY_ORDERED`(`ORDERED`와 `FAILED`가 섞임) · `PROCESSING`(처리 중, 품목이 비어 있을 수 있음) |
| `paymentStatus` | `PAID` · `PENDING` |
| `deliveryStatus` | `PREPARING` · `SHIPPED` · `DELIVERED` · `null` |
| 품목 `status` | `ORDERED` · `FAILED` |
| 품목 `reason` | `FAILED`일 때만 있고 반드시 있음 (예: `OUT_OF_STOCK`). 쇼핑몰은 주문된 품목에 이 칸을 빼고 보내므로, 빠지면 `null`로 읽습니다 |

상품의 `expectedDeliveryDate`는 재고가 있을 때(`inStock: true`)만 있고, 그때는 반드시 있습니다. 품절이면 `null`입니다.

주문 접수 · 결제 · 배송을 다른 칸으로 나눕니다 ([도메인 규칙 주문 · 결제 · 입고 결과](../../docs/rules/domain.md#주문--결제--입고-결과)). 값 목록은 목업 쇼핑몰 기준이고, 실제 쇼핑몰을 검증하면서 늘어날 수 있습니다.
