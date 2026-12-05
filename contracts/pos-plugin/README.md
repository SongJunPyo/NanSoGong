# 토스 POS 플러그인 ↔ Spring 쿠폰 API (#393)

우리 토스 POS 플러그인(`pos-plugin/`)이 부르는 `/api/pos-plugin/coupons/**` 의 모양입니다. 플러그인과 서버를 같이 고칩니다 (Java: `PosPluginCouponController`, 흐름 테스트: `CouponPosSyncFlowTest`).

## 공통

- 인증: 헤더 `X-Plugin-Key` = 사장님이 앱에서 **연동마다 발급한 키** (`POST /api/stores/{storeId}/integrations/{integrationId}/plugin-key`, 응답에 한 번만 나옴).
  플러그인은 빌드에 키를 넣지 않고 POS 플러그인 설정 탭에서 읽습니다. 서버는 SHA-256 만 저장합니다(`integration.plugin_key_hash`).
  키가 없거나 모르는 키 · 해제했거나 다시 발급해 바뀐 키면 401 `INVALID_PLUGIN_KEY`. 사용자 JWT 로는 들어올 수 없습니다
- 매장: 키를 발급한 연결된(`CONNECTED`) 토스 연동의 매장입니다. 본문 `merchantId`(= 플러그인 `posPluginSdk.merchant.getMerchant().id`, 문자열)가
  그 연동의 가맹점 ID(`integration.external_store_id`)와 다르면 403 `PLUGIN_KEY_MISMATCH` (다른 매장의 키를 옮겨 쓰는 것을 막는다)
- 본문: JSON 객체. 플러그인 `http.post` 에 문자열을 넘기면 JSON 문자열로 한 번 더 감싸 보내는데(2026-12-03 POS 시험), 서버는 그 모양도 한 번 더 풀어 받습니다
- 오류: `{ code, message }`. `message` 는 직원에게 그대로 보여 줄 수 있는 문장입니다. 형식 오류는 400 `INVALID_REQUEST`
- 시각은 서버의 지금(한국 시간)입니다. 금액은 원 단위 정수입니다

## 흐름

```
POS 켜짐 ──→ applicable(lines: [])          쿠폰을 받아 감 → 플러그인을 기다리던 쿠폰이 POS 반영 완료(SYNCED)
장바구니 바뀜 → applicable(lines)            쓸 수 있는 쿠폰이 있으면 알림 [쿠폰 적용]
직원이 누름 ──→ (장바구니에 다른 할인이 있으면 적용하지 않음)
            → apply(couponId, lines)       할인 확정 + 사용 한도 1회분 5분 예약 → holdId (쓸 수 없거나 한도가 다 잡혔으면 409)
            → order.add(장바구니 + 주문 할인 { amountMoney: discountAmount, title: discountTitle })
                 실패하면 release(holdId)
            → use(couponId, holdId, orderId, orderAmount)   coupon_redemption USE. POS 저장소에 먼저 남기고, 실패하면 다음 호출 · 다음 실행 때 다시 보낸다
            → draftOrder.clear()           주문을 만드는 사이 장바구니가 바뀌었으면 비우지 않고 직원에게 알린다
직원이 주문 목록에서 그 주문을 결제
```

## `POST /api/pos-plugin/coupons/applicable`

```json
{
  "merchantId": "123456",
  "lines": [
    { "itemId": "ITEM-LATTE", "title": "카페라떼", "quantity": 2, "unitPrice": 4500 },
    { "itemId": "ITEM-COOKIE", "title": "쿠키", "quantity": 1, "unitPrice": 3000 }
  ]
}
```

- `title`(필수): 토스 상품 이름. 앞뒤 공백을 뺀 이름이 POS 메뉴 연결의 POS 메뉴 코드입니다 (`PosMenuClient.menuCode`, 판매 수집 #352 와 같은 기준)
- `itemId`: 토스 상품 ID. 응답에서 할인 받는 줄을 가리킬 때만 씁니다. `unitPrice`: 옵션을 뺀 메뉴 1개 가격
- `lines` 는 최대 100줄, 빈 목록이면 쿠폰만 받아 가고 빈 목록을 돌려줍니다

```json
{
  "coupons": [
    { "couponId": 41, "code": "NSG-41", "name": "평일 오후 라떼 500원", "discountAmount": 500,
      "itemId": "ITEM-LATTE", "itemTitle": "카페라떼", "discountTitle": "[난소공] 평일 오후 라떼 500원", "holdId": null }
  ]
}
```

쓸 수 있는 쿠폰 (할인 큰 순):

- POS 반영 완료(`SYNCED`) · 이 연동의 쿠폰 · 운영 기간 안
- 요일(`daysOfWeek`, 빈 목록이면 매일) · 시간대(`timeRanges`, 시작 ≤ 지금 < 끝, 빈 목록이면 하루 종일)
- 사용 한도 남음: 사용 수 + 지금 잡힌 적용 예약 < min(`issueQty`, `usageLimitQty`).
  사용 수 = `USE` 수 − 되돌린 것이 확실한 사용 수 (그 `USE` 를 가리키는 `CANCEL` 이 매장 · 연동 · 쿠폰이 같고 할인액 전체를 되돌리며, 그 사용에 다른 취소 · 환불이 없을 때만. 쿠폰 성과 집계와 같은 기준)
  수정 쿠폰은 같은 매장·연동의 `parent_coupon_id`를 원 버전까지 따라가 현재·이전 버전의 순사용과 유효한 적용 예약을 함께 센다. 30회 중 29회를 사용했다면 같은 30회 한도로 수정해도 1회만 더 사용할 수 있다. 수정 뒤 도착한 원 버전 사용·취소와 예약 해제도 반영하며, 예약과 사용은 한 SQL 스냅숏에서 읽어 전환 중 한도를 잘못 되살리지 않는다. 원 사용 기록과 각 버전의 조건·성과 기록은 옮기거나 바꾸지 않는다.
- 장바구니에 대상 메뉴가 있음 (`menuIds` 빈 목록이면 매장 전체 메뉴). POS 메뉴 연결이 안 된 상품은 대상이 아닙니다

할인액 = **쿠폰 1번 = 메뉴 1개 할인** ([쿠폰 제안 계약](../coupon-suggest/README.md)의 `maxDiscountAmount` 와 같은 기준). 대상 메뉴 줄마다 1개 할인액을 계산해 가장 큰 것입니다.

- `AMOUNT`: `discountValue`
- `RATE`: 앱 메뉴 판매가 × 할인율, 원 미만 버림. POS 가격이 앱 판매가보다 싸면 POS 가격 기준 (승인 때 검증한 금액을 넘지 않게)
- 둘 다 POS 메뉴 1개 가격을 넘지 않고, 옵션 가격에는 할인하지 않습니다

## `POST /api/pos-plugin/coupons/apply`

요청은 `applicable` 과 같고 `couponId` 를 더합니다. 응답은 `coupons[]` 의 한 항목에 `holdId` 가 채워진 것입니다.

- 쿠폰 행을 잠그고 한도를 본 뒤 1회분을 **5분 동안 예약**합니다 (`coupon_apply_hold`). 여러 POS 가 같은 쿠폰을 동시에 적용해도 한도를 넘지 않습니다
- 지금 장바구니에 그 쿠폰을 쓸 수 없거나 한도가 다 잡혔으면 409 `COUPON_NOT_APPLICABLE`
- 예약은 `use` 로 사용이 되거나, `release` 로 풀리거나, 5분이 지나면 한도 계산에서 빠집니다

## `POST /api/pos-plugin/coupons/use`

```json
{ "merchantId": "123456", "couponId": 41, "holdId": 77, "orderId": "8f1c…", "orderAmount": 12000 }
```

- `holdId`: `apply` 응답의 값. **할인액은 받지 않고** 그 예약에 서버가 확정해 둔 값으로 기록합니다
- `orderId`: `order.add` 가 돌려준 토스 주문 ID (최대 80자). `orderAmount`: 할인 뒤 결제할 금액 (원, 정수)
- `coupon_redemption` 에 `USE` 를 남깁니다: `external_event_id` = `plugin-order:{orderId}`, `pos_coupon_code` = `NSG-{couponId}`, `sales_order_id` 는 비어 있습니다
- 같은 주문은 한 번만 남습니다: 같은 쿠폰·할인액·주문액으로 다시 보내면 200 `{ "recorded": false }`, 처음이면 `{ "recorded": true }`. 같은 주문 ID로 다른 내용이 오면 409 `COUPON_EVENT_CONFLICT`이며 기존 기록은 바꾸지 않습니다. 이때 아직 주문에 쓰지 않은 예약은 서버가 풀어 한도에서 빼고, 그 예약으로 다시 보내면 409 `HOLD_RELEASED`입니다
- 쿠폰 성과(사용 건수 · 할인액 · 적용 매출)는 판매 주문 연결 전에도 이 기록을 1건으로 셉니다 (토스 주문마다 한 번만 남기 때문). 토스 주문 ID 는 성과 · 내역 응답에 넣지 않습니다
- 예약이 5분이 지나 만료된 뒤 와도 주문은 이미 POS 에 있으므로 기록합니다
- 다른 매장 · 연동의 쿠폰이면 404 `COUPON_NOT_FOUND`, 이 연동 · 쿠폰의 예약이 아니면 404 `HOLD_NOT_FOUND`,
  `release` 로 푼 예약이면 409 `HOLD_RELEASED`, 다른 주문에 이미 쓴 예약이면 409 `HOLD_ALREADY_USED`. 플러그인은 이 네 가지와 `COUPON_EVENT_CONFLICT` · 400만 재전송 대상에서 빼고 나머지(401 · 403 · 5xx · 연결 오류)는 다시 보냅니다. 충돌로 버린 기록은 서버가 warn 로그(storeId · integrationId · couponId · holdId)로 남깁니다. 이전 버전 플러그인은 `COUPON_EVENT_CONFLICT`를 계속 다시 보내 큐가 막힙니다. 그래서 **플러그인을 먼저** 새로 빌드해 배포하고 서버는 그 뒤에 배포합니다 (새 플러그인은 이전 서버와도 그대로 동작합니다)

## `POST /api/pos-plugin/coupons/release`

```json
{ "merchantId": "123456", "holdId": 77 }
```

- `order.add` 가 실패했을 때 예약을 풉니다. 204. 이미 풀었으면 그대로 204
- 이 연동의 예약이 아니면 404 `HOLD_NOT_FOUND`, 이미 사용으로 기록된 예약이면 409 `HOLD_ALREADY_USED`

## 아직 안 하는 것

- 결제 취소 · 환불 → `CANCEL` · `REFUND` (웹훅 #353 · 판매 수집 #352 과 같이)
- 사용 기록 ↔ 판매 주문(`sales_order_id`) 연결: 판매 수집(#352)이 토스 주문을 저장할 때 같은 주문 ID 로 잇습니다
