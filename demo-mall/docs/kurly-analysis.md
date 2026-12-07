# 컬리 웹 구조 분석 → 목업 쇼핑몰 설계 기준

분석 방법: 공개 페이지 5개의 HTML, Next.js 페이지 데이터(`__NEXT_DATA__`), 공개 JS 번들의 API 경로와 화면 문구.
로그인 · 주문은 실제로 하지 않았다. API를 직접 호출하지도 않았다. 화면 캡처(레이아웃 · 색 · 간격)는 아직 없다.

---

## 1. 전체 구조

| 항목 | 컬리 | 목업에 적용 |
|---|---|---|
| 프론트 | Next.js (pages 라우터, Turbopack 빌드), React Query(`dehydratedState`), Redux 일부 | Next.js 하나로 Vercel 배포 |
| API | 별도 호스트 `api.kurly.com` + 서비스별 경로 (`/search/v4`, `/external-cart/v2`, `/order/v2` …) | 같은 앱의 `/api/...` route handler + Postgres |
| 렌더링 | 상품 상세 · 메인: 서버에서 데이터 채움 / 검색 · 장바구니 · 로그인: 화면 껍데기만 서버, 데이터는 브라우저에서 API 호출 | 동일하게 해도 되고, 전부 서버 렌더링도 무방 |
| 이미지 | CDN (`product-image.kurly.com`, `img-cf.kurly.com`) | 자체 placeholder 이미지 (컬리 이미지 사용 금지) |

## 2. 페이지 목록 (URL)

| 페이지 | 컬리 URL | 목업 | 비고 |
|---|---|---|---|
| 메인 | `/main` | ✅ 단순화 | 배너 + 카테고리 + 상품 묶음 몇 개 |
| 검색 결과 | `/search?sword=우유&page=1&sorted_type=&filters=` | ✅ | 검색어 파라미터 이름이 `sword` |
| 상품 상세 | `/goods/{productCode}` | ✅ | |
| 장바구니 | `/cart` | ✅ | |
| 로그인 | `/member/login?internalUrl=%2Fcart` | ✅ | 로그인 뒤 `internalUrl` 로 돌아감 |
| 회원가입 | `/member/signup` | ✅ 단순화 | 아이디 · 비밀번호 · 이름 · 휴대폰 · 이메일 |
| 주문서 | `/order/checkout` | ✅ (아래 6장 차이점) | |
| 결제 진행 | `/order/checkout/process/{toss|kakao-pay|naver-pay|kurlypay…}` | △ 가짜 결제 화면 1개 | 실제 결제 없음 |
| 주문 완료 · 실패 | `/order/checkout/success`, `/order/checkout/fail` | ✅ | |
| 주문 내역 | `/mypage/order`, `/mypage/order/{orderNo}` | ✅ | 우리 서비스가 결제 완료를 확인하는 곳 |
| 배송지 관리 | `/mypage/address`, `/address/shipping-address/*` | ✅ | |
| 결제수단 관리 | (컬리페이 등록 화면) | ✅ 목업 전용 | 결제수단 "선택"만 저장 |
| 쿠폰 · 적립금 · 멤버스 · 선물 · 픽업 · 후기 · 문의 | 다수 | ❌ 제외 | |

## 3. 화면별 구성

### 3-1. 로그인
- 입력: 아이디, 비밀번호. 빈 칸이면 "아이디를 입력해주세요" · "비밀번호를 입력해주세요".
- 링크: 아이디 찾기, 비밀번호 찾기, 회원가입. 간편 로그인(카카오 · 네이버)은 제외.
- 로그인이 필요한 동작(주문하기 등)을 비로그인으로 누르면 알림 "로그인하셔야 본 서비스를 이용하실 수 있습니다." 후 `/member/login?internalUrl=<지금 주소>` 로 이동.
- 비로그인 장바구니(게스트 장바구니, `guestId` 헤더)가 있고 로그인할 때 합쳐진다. → 목업은 **비로그인 담기 불가**로 단순화해도 된다.

### 3-2. 검색 결과
- 정렬: 추천순 · 신상품순 · 판매량순 · 혜택순 · 낮은 가격순 · 높은 가격순. → 목업은 추천순 · 낮은 가격순 · 높은 가격순 · 신상품순 정도.
- 결과 수 표시, 결과 없음 화면 있음, 페이지 번호(`page`).
- 상품 카드 칸 (메인 데이터에서 확인):

| 칸 | 예 | 목업 |
|---|---|---|
| `no` | 1000350168 | ✅ 상품 번호 |
| `name` | `[서울우유] 나 100% 우유 (200mL X 3개)` — **[브랜드] 이름 (용량)** 형식 | ✅ |
| `short_description` | 깔끔한 맛이 매력적인 흰 우유 | ✅ |
| `sales_price` · `discounted_price` · `discount_rate` | 24900 · 19900 · 20 | ✅ 할인율 + 할인가 + 취소선 원가 |
| `delivery_type_infos` | 샛별배송 | ✅ 배지 |
| `is_sold_out` · `sold_out_title` | 품절 표시 | ✅ |
| `review_count` | "9,999+" (문자열) | ✅ 숫자로 단순화 |
| `tags` · `stickers` | Kurly Only, 특가 스티커 | △ 선택 |

- 카드의 장바구니 버튼 → 수량 선택 창 → 담기. 완료 알림 "장바구니에 상품을 담았습니다." (이미 있으면 "이미 담은 상품의 수량을 추가했습니다.")

### 3-3. 상품 상세 (`/goods/5097522` 데이터 기준)

| 칸 | 예 | 목업 |
|---|---|---|
| `name` · `shortDescription` | | ✅ |
| `basePrice` · `discountedPrice` · `discountRate` | 3180 · null · 0 | ✅ |
| **`unitPriceText`** | **"100mL 당 530원"** | ✅ **꼭 넣기.** AI 최저가 비교 근거 |
| `salesUnit` · `volume` | 1묶음 · 200mL*3개입 | ✅ |
| `deliveryTypeInfos` | 샛별배송 · 내일 아침 / "23시 전 주문 시 수도권/충청 내일 아침 7시 전 도착" | ✅ 문구 단순화 |
| `deliveryFeeDescription` | "3,000원 (4만원 이상 무료)" | ✅ |
| `storageTypes` | `COLD` (냉장) / `FROZEN` / `AMBIENT` | ✅ 장바구니 묶음 기준 |
| `minEa` · `maxEa` | 1 · 40 | ✅ 수량 한도 |
| `isSoldOut` · `isLowStock` · `stockThreshold` | false · false · 10 | ✅ |
| `sellerName` · `brandInfo` | 컬리 · 서울우유 | ✅ |
| `expirationDate` | "수령일 포함 최소 5일 이상 남은 제품" | △ |
| `allergy` · `productNotice` | 상품 고시 정보 | △ 간단히 |
| **`dealProducts[]`** | 옵션(딜) 목록. 각 줄에 `no`, `name`, `basePrice`, `isSoldOut`, `minEa`, `maxEa` | ✅ **중요** |

- **상품(`productNo`)과 옵션(`dealProductNo`)이 분리되어 있다.** 장바구니 · 주문은 옵션 번호로 담는다. 옵션이 없는 상품도 옵션 1개(`dealProducts` 길이 1)를 가진다. 예: 원두 1kg 상품 → 옵션 "홀빈" · "드립용 분쇄".
- 버튼: 수량 −/+ → [장바구니 담기]. "바로구매"(`isDirectOrder`)는 상품에 따라 있다. → 목업은 장바구니 경유만.

### 3-4. 장바구니
- **보관 방법별로 묶는다**: 냉장 · 냉동 · 상온. 배송 유형(샛별배송 · 하루배송 · 판매자배송)도 표시.
- 상단: 전체선택 `n/m`, 선택삭제. 줄마다 체크 · 수량 −/+ · 삭제.
- **배송지를 장바구니에서 고른다.** 없으면 "배송지를 입력해주세요". 주문서에서는 "장바구니, 마이컬리에서 배송지를 변경할 수 있어요."라고 안내만 한다.
- 금액 요약: 상품금액, 상품할인금액, 배송비, (쿠폰할인), **결제예정금액**.
- 버튼: **"N원 주문하기"**. 선택 없음 → "상품을 선택해주세요". 품절 · 판매종료 상품이 섞이면 "제외하고 주문".
- 장바구니는 서버(회원 계정)에 저장된다. 6개월 뒤 자동 정리 문구가 있다.

### 3-5. 주문서 (`/order/checkout`)
위에서 아래로:

| 영역 | 내용 | 목업 |
|---|---|---|
| 주문 상품 | 접힌 목록 ("○○ 외 n건") | ✅ |
| 주문자 정보 | 보내는 분(이름) · 휴대폰 · 이메일. **회원 정보에서 읽기 전용**. 하나라도 없으면 "주문을 위해 회원님의 이름, 연락처, 이메일 정보가 모두 필요합니다." | ✅ |
| 배송 정보 | 배송지(기본배송지 배지), 받으실 분 · 연락처, **배송 요청사항**(받으실 장소: 문 앞 · 경비실 등, 공동현관 출입 방법) | ✅ 요청사항은 계정에 저장된 값 |
| 쿠폰 · 적립금 · 상품권 | | ❌ |
| 결제 수단 | 컬리페이(등록 카드 · 계좌), 신용카드, 간편결제(네이버페이 · 카카오페이 · 토스페이), 휴대폰 결제 | ✅ **선택만**. 지난번 선택을 기본값으로 |
| 개인정보 및 결제 동의 | "위 내용을 확인 하였으며 결제에 동의합니다." (+ 제3자 제공 동의) | ✅ 체크박스 |
| 결제 금액 | 주문금액, 상품금액, 상품할인금액, 배송비, **최종 결제금액** | ✅ |
| 버튼 | **"N원 결제하기"**. 결제수단 미선택 → "결제수단을 선택해주세요." | ✅ |

- 주문서에는 **유효 시간**이 있다: "주문 시간이 초과되어 장바구니로 이동합니다. 주문을 다시 시도해주세요."
- 주문서를 여는 사이 상품 정보가 바뀌면: "상품 정보가 변경되었습니다. 다시 시도해주세요." / "배송유형이 변경되어 주문서의 상품 정보가 업데이트됩니다. 장바구니를 다시 확인해주세요."

### 3-6. 주문 완료
- "주문을 완료했어요.", 주문번호(복사 버튼: "주문번호가 복사되었어요."), 주문 금액 · 최종 결제금액, [주문 상세보기].
- 취소 안내: "[주문완료] 또는 [배송준비중] 상태에서만 주문을 취소할 수 있어요."

## 4. 주문 흐름과 API (번들에서 확인한 경로)

```
상품 상세  ── POST /external-cart/v2/add   { cartItems: [{ dealProductNo, quantity }] }
장바구니   ── POST /external-cart/v2/change (수량 변경)  · /external-cart/v2/sync · /refresh
           ── POST /order/v2/proceed-to-checkout  (선택 상품 · 가격 · 배송유형 검증)
                 실패 코드 예: 4054/4055/4065 상품 정보 변경, 4056 배송유형 변경, 4044 로그인 필요
주문서     ── GET  /order/v1/checkout           (주문자 · 상품 · 배송지 · 금액)
           ── GET  /order/v1/payment-methods
           ── POST /order/v1/payment-price/calculate (결제수단 · 할인 반영 금액 재계산)
           ── POST /order/v2/place-order        (주문 생성 → 결제사 화면으로)
결제사     ── /order/checkout/process/{결제수단} → POST /order/v1/payment-complete
                                               (취소 → /order/v1/payment-cancel)
완료       ── /order/checkout/success
```

- 배송지: `/addressbook/v1/common/addresses`, 장바구니 배송지 변경 `/addressbook/v1/cart/addresses/{id}/change-current-address`.
- 회원 정보: `/member/proxy/member-main/v1/member/info/simple`.
- 검색: `GET /search/v4/sites/market/normal-search?keyword=&sortType=&page=&filters=`.
- **주문 생성(`place-order`)과 결제 완료(`payment-complete`)가 따로 있다.** 난소공 도메인 규칙의 "주문 접수 · 결제 분리"와 맞는다.

## 5. 목업 데이터 모델 (제안)

```
member          id, login_id, password_hash, name, phone, email
address         id, member_id, label, receiver_name, receiver_phone, zipcode, address1, address2,
                is_default, pickup_place(문 앞/경비실…), entrance_method
payment_method  id, member_id, type(TOSS_PAY/KAKAO_PAY/NAVER_PAY/CARD…), label, is_default   ← 선택값만
product         no, mall, brand, name, short_description, image_url, category, storage_type,
                delivery_type, review_count, created_at
deal_product    no, product_no, name, base_price, discounted_price, unit_label, unit_amount(예: 100 mL),
                unit_price_text, min_ea, max_ea, stock, is_sold_out
cart_item       member_id, deal_product_no, quantity, selected
checkout        id, member_id, status(OPEN/PLACED/EXPIRED), items_snapshot, address_id,
                payment_method_id, amounts, expires_at, created_by(USER/AGENT)
orders          order_no, checkout_id, member_id, order_status, payment_status, items, total_amount, ordered_at, paid_at
agent_link      id, member_id, client_id, token_hash, scope, expires_at, revoked_at   ← 난소공 계정 연결
```

## 6. 컬리와 다르게 가져갈 것 (난소공 흐름 때문에)

| 항목 | 컬리 (확인된 범위) | 목업 | 이유 |
|---|---|---|---|
| 주문서 주소 | `/order/checkout`. URL에 주문서 ID가 보이지 않는다. 회원 세션에 묶인 서버 쪽 주문서로 보인다 | `/order/checkout/{checkoutId}` | 서버의 Playwright가 만든 주문서를 사장님 폰에서 열어야 한다. 주문서 계정과 로그인 계정이 같을 때만 연다 |
| 외부 서비스 연결 | 없음 | `/oauth/authorize` 흉내 → 연결 토큰 | 우리 서비스가 비밀번호를 저장하지 않기 위해 |
| 결제 | 실제 PG | 가짜 결제 화면 → 바로 결제 완료 처리 | 결제 기능 구현 안 함 |
| 결제 완료 알림 | — | 완료 후 `returnUrl` 로 돌려보냄 + 주문 내역에서 확인 | 난소공이 결제 완료를 알아야 함 |
| 쿠폰 · 적립금 · 멤버스 · 선물 · 픽업 · 광고 | 있음 | 없음 | 범위 밖 |
| 게스트 장바구니 | 있음 | 없음 (로그인 필수) | 단순화 |

## 7. 만들 때 주의

- **이름 · 로고 · 보라색 테마 · 컬리 상품 이미지를 그대로 쓰지 않는다.** 구조와 흐름만 닮게 한다. 공개 배포된 닮은 로그인 화면은 피싱 사이트로 분류될 수 있다.
- **Playwright가 찾기 쉽게** 버튼 · 입력칸에 실제 문구와 접근성 이름을 정확히 둔다 (`getByRole('button', { name: '장바구니 담기' })`). 실제 사이트처럼 하려면 `data-testid` 에 기대지 않는 편이 좋다.
- 상품명은 컬리처럼 **`[브랜드] 이름 (용량)`** 형식으로 쓴다. 단가 문구(`100mL 당 530원`)도 넣는다. AI가 이름에서 용량을 읽는 경우와 단가 칸을 읽는 경우를 둘 다 시험할 수 있다.
- 배송비 기준(4만 원 이상 무료)과 품절 · 수량 한도(`maxEa`)를 데이터에 섞는다.
