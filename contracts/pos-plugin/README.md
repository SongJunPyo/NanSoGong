# 토스 POS 플러그인 ↔ Spring 쿠폰 API (#393)

우리 토스 POS 플러그인(`pos-plugin/`)이 부르는 `/api/pos-plugin/coupons/**` 의 모양입니다. 플러그인과 서버를 같이 고칩니다 (Java: `PosPluginCouponController`, 흐름 테스트: `CouponPosSyncFlowTest`).

## 공통

- 인증: 헤더 `X-Plugin-Key` = 서버 `POS_PLUGIN_KEY`. 없거나 틀리면 401 `INVALID_PLUGIN_KEY`. 사용자 JWT 로는 들어올 수 없습니다
- 매장: 본문 `merchantId` = 플러그인 `posPluginSdk.merchant.getMerchant().id` (문자열). 연결된(`CONNECTED`) 토스 연동(`integration.external_store_id`)이 없으면 404 `POS_NOT_CONNECTED`
- 본문: JSON 객체. 플러그인 `http.post` 에 문자열을 넘기면 JSON 문자열로 한 번 더 감싸 보내는데(2026-12-03 POS 시험), 서버는 그 모양도 한 번 더 풀어 받습니다
- 오류: `{ code, message }`. `message` 는 직원에게 그대로 보여 줄 수 있는 문장입니다. 형식 오류는 400 `INVALID_REQUEST`
- 시각은 서버의 지금(한국 시간)입니다. 금액은 원 단위 정수입니다

## 흐름

```
POS 켜짐 ──→ applicable(lines: [])          쿠폰을 받아 감 → 플러그인을 기다리던 쿠폰이 POS 반영 완료(SYNCED)
장바구니 바뀜 → applicable(lines)            쓸 수 있는 쿠폰이 있으면 알림 [쿠폰 적용]
직원이 누름 ──→ apply(couponId, lines)       할인 확정 (그사이 쓸 수 없게 됐으면 409)
            → order.add(장바구니 + 주문 할인 { amountMoney: discountAmount, title: discountTitle })
            → draftOrder.clear()
            → use(couponId, orderId, …)     coupon_redemption USE. 실패하면 다음 호출 때 다시 보낸다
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

- `itemId`: 토스 상품 ID (POS 메뉴 연결의 POS 메뉴 코드). `unitPrice`: 옵션을 뺀 메뉴 1개 가격
- `lines` 는 최대 100줄, 빈 목록이면 쿠폰만 받아 가고 빈 목록을 돌려줍니다

```json
{
  "coupons": [
    { "couponId": 41, "code": "NSG-41", "name": "평일 오후 라떼 500원", "discountAmount": 500,
      "itemId": "ITEM-LATTE", "itemTitle": "카페라떼", "discountTitle": "[난소공] 평일 오후 라떼 500원" }
  ]
}
```

쓸 수 있는 쿠폰 (할인 큰 순):

- POS 반영 완료(`SYNCED`) · 이 연동의 쿠폰 · 운영 기간 안
- 요일(`daysOfWeek`, 빈 목록이면 매일) · 시간대(`timeRanges`, 시작 ≤ 지금 < 끝, 빈 목록이면 하루 종일)
- 사용 한도 남음: 기록된 `USE` − `CANCEL` < min(`issueQty`, `usageLimitQty`)
- 장바구니에 대상 메뉴가 있음 (`menuIds` 빈 목록이면 매장 전체 메뉴). POS 메뉴 연결이 안 된 상품은 대상이 아닙니다

할인액 = **쿠폰 1번 = 메뉴 1개 할인** ([쿠폰 제안 계약](../coupon-suggest/README.md)의 `maxDiscountAmount` 와 같은 기준). 대상 메뉴 줄마다 1개 할인액을 계산해 가장 큰 것입니다.

- `AMOUNT`: `discountValue`
- `RATE`: 앱 메뉴 판매가 × 할인율, 원 미만 버림. POS 가격이 앱 판매가보다 싸면 POS 가격 기준 (승인 때 검증한 금액을 넘지 않게)
- 둘 다 POS 메뉴 1개 가격을 넘지 않고, 옵션 가격에는 할인하지 않습니다

## `POST /api/pos-plugin/coupons/apply`

요청은 `applicable` 과 같고 `couponId` 를 더합니다. 응답은 `coupons[]` 의 한 항목입니다. 지금 장바구니에 그 쿠폰을 쓸 수 없으면 409 `COUPON_NOT_APPLICABLE`.

## `POST /api/pos-plugin/coupons/use`

```json
{ "merchantId": "123456", "couponId": 41, "orderId": "8f1c…", "discountAmount": 500, "orderAmount": 12000 }
```

- `orderId`: `order.add` 가 돌려준 토스 주문 ID (최대 80자). `orderAmount`: 할인 뒤 결제할 금액
- `coupon_redemption` 에 `USE` 를 남깁니다: `external_event_id` = `plugin-order:{orderId}`, `pos_coupon_code` = `NSG-{couponId}`, `sales_order_id` 는 비어 있습니다
- 같은 주문은 한 번만 남습니다: 다시 보내면 200 `{ "recorded": false }`, 처음이면 `{ "recorded": true }`
- 쿠폰 성과(사용 건수 · 할인액 · 적용 매출)는 판매 주문 연결 전에도 이 기록을 1건으로 셉니다 (토스 주문마다 한 번만 남기 때문). 토스 주문 ID 는 성과 · 내역 응답에 넣지 않습니다
- 주문은 이미 POS 에 있으므로 한도를 넘었어도 기록합니다. POS 반영 전이거나 다른 매장 · 연동의 쿠폰이면 404 `COUPON_NOT_FOUND`

## 아직 안 하는 것

- 결제 취소 · 환불 → `CANCEL` · `REFUND` (웹훅 #353 · 판매 수집 #352 과 같이)
- 사용 기록 ↔ 판매 주문(`sales_order_id`) 연결: 판매 수집(#352)이 토스 주문을 저장할 때 같은 주문 ID 로 잇습니다
