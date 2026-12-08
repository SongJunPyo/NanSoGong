# demo-mall (새벽곳간 · 한바구니)

난소공의 AI 발주(Playwright 실행기)가 실제로 접속해 주문할 **시연용 가상 쇼핑몰**이다. 코드 하나로 쇼핑몰 두 개를 만든다. 빌드할 때 환경변수 `NEXT_PUBLIC_MALL` 로 고른다.

| 쇼핑몰 | `NEXT_PUBLIC_MALL` | 참고한 곳 | 성격 | 로컬 주소 | 배포 주소 (Vercel 프로젝트) |
|---|---|---|---|---|---|
| 새벽곳간 | (없음) | 컬리 ([분석](docs/kurly-analysis.md)) | 직매입 · 새벽배송. 배송비 한 가지 규칙 (3,000원, 4만 원 이상 무료) | http://localhost:3100 | https://saebyeok-mall-lilac.vercel.app (`saebyeok-mall`) |
| 한바구니 | `hanbaguni` | 11번가 ([분석](docs/11st-analysis.md)) | 오픈마켓. **판매자 6곳**, 판매자별 배송비 · 도착일, 같은 상품을 여러 판매자가 판매, 광고 상품 | http://localhost:3200 | https://hanbaguni-mall.vercel.app (`hanbaguni-mall`) |

- 참고한 곳의 이름 · 로고 · 색 · 글꼴 · 상품 사진은 쓰지 않는다. 구조와 흐름만 따른다.
- 실제 결제 · 배송은 없다. 결제수단은 선택만 하고, 결제 화면에서 승인 버튼을 누르면 결제 완료가 된다.
- 상품: 카페 재료 10종(우유 · 원두 · 딸기 · 휘핑크림 · 바닐라시럽 · 버터 · 계란 · 크림치즈 · 콜드브루 · 아이스티) × 10개 ([src/data/products.js](src/data/products.js)). 한바구니는 상품마다 판매자 1곳 + 재료별 앞쪽 3개 상품은 판매자 3곳이 팔아서 160개다.
- 시연 계정: `cafe01` / `demo1234` (두 쇼핑몰 같음, `npm run db:setup` 이 넣는다)
- 회원 · 장바구니 · 주문서 · 주문은 **서버 DB(PostgreSQL)** 에 둔다 (#482). 그래서 서버의 실행기(Playwright)가 만든 주문서 링크를 사장님 폰에서 같은 계정으로 열어 결제할 수 있다. 비로그인 장바구니만 브라우저에 두고 로그인하면 합친다.

## 실행

DB 가 있어야 로그인 · 장바구니 · 주문이 된다. 로컬은 PostgreSQL 컨테이너를 하나 띄우고 `demo-mall/.env.local` 에 주소를 넣는다 (`.env*` 는 커밋되지 않는다).

```bash
docker run -d --name demo-mall-pg -p 55433:5432 -e POSTGRES_PASSWORD=demo -e POSTGRES_DB=mall postgres:17-alpine
echo 'DATABASE_URL=postgres://postgres:demo@localhost:55433/mall' > demo-mall/.env.local
```

```bash
cd demo-mall
npm ci
npm run db:setup           # 표 만들기 + 시연 계정 (여러 번 돌려도 된다)
npm run dev                # 새벽곳간 http://localhost:3100
npm run dev:hanbaguni      # 한바구니 http://localhost:3200 (동시에 띄워도 된다)
npm run build              # 새벽곳간 배포 전 확인
npm run build:hanbaguni    # 한바구니 배포 전 확인
npm test                   # 단위 테스트 (장바구니 · 결제 수량 빼기 · returnUrl 검증 · 연결 토큰 · 실행기가 읽는 값 · 주문서 만료 · 결제 규칙, node:test)
TEST_DATABASE_URL=postgres://postgres:demo@localhost:55433/mall npm test   # + DB 흐름 테스트 (다른 기기 결제 · 다른 계정 · 만료 · 두 번 결제)
```

## 구조

| 위치 | 내용 |
|---|---|
| [src/mall/config.js](src/mall/config.js) | 쇼핑몰 고르기 (`MALL_ID` · 이름 · 기본 결제수단) |
| [src/app/globals.css](src/app/globals.css) | 색 · 글꼴. 한바구니는 `:root[data-mall='hanbaguni']` 에서 같은 색 이름의 값만 바꾼다 |
| `src/app/`, `src/components/` | 새벽곳간 화면 + 두 쇼핑몰이 같이 쓰는 화면 (장바구니 · 주문서 · 결제 · 마이페이지) |
| [src/malls/hanbaguni/](src/malls/hanbaguni/) | 한바구니 전용 화면 (머리말 · 메인 · 검색 목록형 · 상품 상세 · 로그인) |
| [src/lib/store.js](src/lib/store.js) | 화면 상태. 같은 이름의 함수(`login` · `addToCart` · `proceedToCheckout` · `placeOrder` · `completePayment` 등)가 `/api/*` 를 부른다. 첫 로그인 상태(`/api/me`)를 받기 전에는 담기 · 구매 버튼이 비활성이다 |
| [db/schema.sql](db/schema.sql), [scripts/db-setup.mjs](scripts/db-setup.mjs) | 표 (회원 · 세션 · 주문서 · 주문. 배송지 · 장바구니 · 기본 결제수단은 회원 행의 칸). 두 쇼핑몰이 DB 하나를 `mall` 칸으로 나눠 쓴다 |
| [src/server/](src/server/), `src/app/api/` | 서버 API. `repo.js` DB 작업 (계정 행을 잠가 같은 계정 작업을 줄 세운다), `mall.js` 요청 값 확인 · 주문서 줄 만들기, `session.js` 로그인 쿠키(httpOnly) |
| [src/lib/lines.js](src/lib/lines.js) | 줄 · 금액 계산. 배송비는 판매자별로 계산해서 더한다 |
| [src/lib/checkoutRules.js](src/lib/checkoutRules.js) | 주문서 열기 · 주문 · 결제 승인 · 취소 규칙 (만든 계정만, 30분, 한 번만) |
| [src/lib/connectToken.js](src/lib/connectToken.js), `src/app/api/connect/` | 난소공 연결 서명 토큰 · 서버 API (code 발급 · 토큰 교환 · 토큰 확인) |
| [src/lib/facts.js](src/lib/facts.js) | 실행기가 읽는 값(`data-*` 속성) · 도착 예정일 계산 ([실행기가 읽는 값](#실행기가-읽는-값)) |
| [src/lib/checkout.js](src/lib/checkout.js) | 새 주문서를 만들 때 이전 주문서 만료 (서버가 쓴다) |

## 화면과 주소 (두 쇼핑몰 같음)

| 화면 | 주소 | 비고 |
|---|---|---|
| 메인 | `/main` | |
| 검색 | `/search?sword=우유&page=1&sorted_type=price_asc` | 새벽곳간 정렬 `new` · `sales` · `benefit` · `price_asc` · `price_desc`, 필터 `category` · `delivery`<br>한바구니 정렬 `price_asc` · `price_desc` · `review` · `new`, 필터 `benefit=free·fast` · `seller=HB01~HB06` · `category` |
| 상품 고르기 (난소공) | `/search?sword=우유&pick=1&return_url=` | 난소공 품목 화면의 "쇼핑몰에서 찾아보기". `return_url` 출처가 `NANSOGONG_REDIRECT_URIS` 와 같을 때만 상위 10개 · 안내 띠를 보여 주고, 이 탭에 돌아갈 주소를 1시간 기억한다. 상품 상세 아래 [등록]이 `mallKey` · `productRef` · `optionId` · `productName` · `sellerName` · `packAmount` · `packUnit` · `packKind` · `price` 를 붙여 돌려보낸다 ([domain.md](../docs/rules/domain.md#거래처--품목-구매-설정) 10) |
| 상품 상세 | `/goods/{상품번호}` | 새벽곳간 `51xxxxx`, 한바구니 `61xxxxx`. 옵션 상품: `5100201` · `6100201`(원두 홀빈 · 분쇄)<br>한바구니는 "이 상품, 다른 판매자도 팔아요" 표가 있다 (예: `6100101`) |
| 장바구니 | `/cart` | 비로그인으로 담고 로그인하면 합쳐진다. 한바구니는 판매자별로 묶고 배송비를 따로 보여 준다 |
| 로그인 | `/member/login?internalUrl=/cart` | 로그인 뒤 `internalUrl` 로 돌아간다 |
| 주문서 | `/order/checkout/{checkoutId}` | **사장님에게 보내는 링크.** 로그인 안 했으면 로그인부터, 다른 계정이면 막힘, 30분 뒤 만료. 같은 계정이 새 주문서를 만들면 결제하지 않은 이전 주문서는 만료된다 (결제 화면까지 갔으면 그 주문은 결제 취소). 한바구니 상품 상세의 [구매하기]는 그 상품만 주문서로 바로 간다 |
| 결제(가짜) | `/order/checkout/process/{toss·kakao-pay·naver-pay·creditcard·phonebill}?orderNo=` | 승인 = 결제 완료, 취소 = 주문서로. 주문서가 만료(30분)됐으면 승인하지 않는다 |
| 주문 완료 | `/order/checkout/success?orderNo=` | 연결 때 등록한 돌아갈 주소가 있으면 [난소공으로 돌아가기] = 그 주소 + `?checkoutId=` |
| 마이페이지 | `/mypage/order` · `/mypage/address` · `/mypage/payment` | 주문 내역 · 배송지 · 기본 결제수단 |
| 난소공과 연결하기 | `/connect/authorize?client_id=nansogong&redirect_uri=&state=&return_url=` | 사장님이 허락하면 code 를 붙여 난소공으로 돌려보낸다 (#465). 계약은 [contracts/mall-connect](../contracts/mall-connect/README.md) |
| 연결 토큰 로그인 | `/connect/session#token=…` | 실행기가 연다. 실패하면 제목 "연결이 만료됐어요" |

Playwright가 찾기 쉽도록 버튼 · 입력칸은 화면 문구 그대로 접근성 이름을 가진다 (`getByRole('button', { name: '장바구니 담기' })`, `getByRole('button', { name: /원 주문하기$/ })`).

- 수량은 +/- 버튼 옆 숫자 칸에 바로 넣을 수 있다. 칸 이름은 옵션 없는 상품이 `수량`, 옵션 상품이 `{옵션 이름} 수량`, 장바구니가 `{상품명} 수량` (옵션 상품은 `{상품명} {옵션 이름} 수량`) 이다 (`getByRole('textbox', { name: '수량' })`). 한 번에 최대 999개, 묶음 상품은 상품마다 정한 최대(5 · 10개)까지다.

## 실행기가 읽는 값

실행기(#462)는 상품 · 검색 · 주문서 · 주문 내역 결과를 화면 문장이 아니라 `data-*` 속성에서 고정 코드로 읽는다 (#516). 속성 이름은 [실행기 계약](../contracts/executor/README.md#data-모양)의 칸 이름을 kebab-case 로 쓴 것이다. 화면 문구 · 접근성 이름은 그대로다.

- 값은 모두 문자열이다. 금액은 원 단위 정수, 시각은 ISO 8601 (UTC, `Z`), 날짜는 한국 날짜 `YYYY-MM-DD`, 참 · 거짓은 `true` · `false`.
- **값이 없으면 속성을 넣지 않는다** (예: 무료 기준이 없는 판매자의 `data-free-shipping-min`).
- 계산은 [src/lib/facts.js](src/lib/facts.js) 한 곳에서 한다.

| 화면 | 요소 | 속성 |
|---|---|---|
| 상품 상세 `/goods/{상품번호}` | `[data-goods]` (보이지 않음. 화면이 뜬 뒤 한 번에 생긴다) | `data-product-id` · `data-seller-name` · `data-pack-qty` · `data-pack-unit`(`mL` · `g` · `개`) · `data-price`(판매가) · `data-shipping-fee` · `data-free-shipping-min` · `data-expected-delivery-date` · `data-in-stock` |
| | 그 안의 `[data-option]` (옵션마다) | `data-option-id`(딜 번호, 예: `51002011`) · `data-option-name` |
| 검색 결과 · 메인 상품 카드 | `article[data-product-id]` | `data-product-id` · `data-seller-name` · `data-price` · `data-shipping-fee` · `data-free-shipping-min` · `data-in-stock` |
| 주문서 `/order/checkout/{checkoutId}` | `[data-checkout]` (보이지 않음) | `data-checkout-id` · `data-checkout-expires-at` · `data-shipping-fee`(주문서 전체 배송비) · `data-total-amount` |
| | 그 안의 `[data-checkout-line]` (줄마다) | `data-product-id` · `data-option-id` · `data-option-name` · `data-qty` · `data-seller-name` · `data-expected-delivery-date` |
| 주문 내역 `/mypage/order` | `[data-order]` (주문 카드. 결제 취소한 주문에는 없다) | `data-order-no` · `data-checkout-id` · `data-order-status`(`ORDERED`) · `data-payment-status`(`PENDING` · `PAID`) · `data-delivery-status` · `data-ordered-at` · `data-paid-amount` |
| | 그 안의 `[data-order-line]` (품목마다) | `data-product-id` · `data-option-id` · `data-qty` |

값을 정한 규칙:

| 값 | 규칙 |
|---|---|
| 옵션 번호 · 이름 | 옵션 번호 = 쇼핑몰 딜 번호(`dealProducts[].no`). 옵션 없는 상품은 딜이 하나이고 이름을 `기본` 으로 준다 |
| 판매자 이름 | 판매 데이터의 판매자. 새벽곳간은 판매자배송 상품도 `새벽곳간` 이다 (상세 화면의 "판매자" 줄은 브랜드를 보여 준다) |
| 도착 예정일 | 지금 주문하면 도착하는 한국 날짜. 새벽곳간: 새벽배송은 밤 11시 전이면 내일 · 지나면 모레, 택배는 모레, 판매자배송(2~3일)은 늦은 쪽 3일. 한바구니: 판매자의 도착 일수(내일 1 · 모레 2 · 3일 이내 3). 재고가 있을 때만 넣는다 |
| | 상품 상세는 빌드 때 만들어 두므로, `[data-goods]` 블록 전체를 브라우저에서 화면이 뜬 뒤 한 번에 그린다 (재고 여부 · 도착 예정일이 따로 나타나지 않게). 실행기는 `[data-goods]` 가 생길 때까지 기다린다. 주문서 줄은 주문서를 만든 시각으로 고정한다 |
| 배송비 | 판매자 기본 배송비. 늘 무료면 `0` 이고 무료 기준은 넣지 않는다. 주문서의 배송비는 판매자별로 계산해 더한 값이다 |
| 결제 금액 · 배송 상태 | 결제 완료(`PAID`)일 때만 넣는다. 배송은 흉내 내지 않아서 결제 완료면 `PREPARING` 이다 |

## 상품 조회 API (`/shop/v1`)

난소공 Spring 이 발주 제안 때 쇼핑몰 상품을 확인하는 API 다 (`SHOP_BASE_URL`). prod 처럼 목업 서버가 없는 곳에서 이 주소를 쓴다 (`https://saebyeok-mall-lilac.vercel.app/shop/v1`). 로그인 없이 공개하고, 응답 모양은 목업 [mock/mappings/shop-demo.json](../mock/mappings/shop-demo.json)과 같다. 값은 위 표와 같은 규칙으로 만든다 ([src/lib/shopApi.js](src/lib/shopApi.js)).

| 요청 | 응답 |
|---|---|
| `GET /shop/v1/products/{상품번호}` | 200 `{ productId, name, sellerName, options[{ optionId, optionName }], packQty, packUnit, price, shippingFee, expectedDeliveryDate, inStock }`. 도착 예정일은 요청 시각 기준이고 품절이면 `null`. 없는 상품은 404 `{ code: PRODUCT_NOT_FOUND }` |
| `GET /shop/v1/products?keyword=우유` | 200 `{ keyword, products[{ productId, name, sellerName, price, shippingFee, inStock }] }`. 화면 검색(추천순)과 같은 순서로 앞 20개. 검색어가 비었거나 100자를 넘으면 400 |

- 단위는 화면과 같이 `mL` · `g` · `개` 로 준다 (목업은 `ml` · `ea`). 난소공 Spring · AI 는 대소문자를 가리지 않고 `개` 를 `ea` 와 같게 읽는다.
- Spring 은 쇼핑몰마다 주소를 따로 두지 않는다. 새벽곳간 주소를 넣으면 제휴몰(한바구니) 후보도 새벽곳간 상품에서 찾는다 ([domain.md](../docs/rules/domain.md#발주-제안) 4).

## 지금 단계의 한계

- 이 기능을 넣기 전에 만든 주문서에는 줄의 도착 예정일이 없다. 그 주문서는 실행기가 대조하지 못한다 (새로 만든다).
- 계정 장바구니는 조작 하나씩 `keepalive` 요청으로 저장한다. 담자마자 다른 화면으로 넘어가도 저장되지만, 넘어간 화면이 저장보다 먼저 장바구니를 읽으면 방금 담은 상품이 잠깐 빠져 보일 수 있다. 주문서는 회원을 잠근 뒤 장바구니를 읽어서, 서버가 처리 중인 담기는 기다린다. 담기 요청이 서버에 닿기도 전에 주문서를 만들면 그 상품은 빠진다. 실행기는 승인 범위 대조로 이런 주문서를 거른다.
- **난소공 연결(#465)은 서명 토큰으로 한다.** 다음은 아직 막지 못한다.
  - 같은 code 를 5분 안에 다시 쓰는 것, 발급한 연결 토큰을 쇼핑몰이 취소하는 것. 연결 끊기는 난소공이 토큰을 지워 더 넘기지 않는 것으로 한다.
- 결제 후 돌아가기 버튼은 https 주소(로컬은 `http://localhost`)일 때만 보인다 ([src/lib/returnUrl.js](src/lib/returnUrl.js)).

## 배포 (Vercel)

**`dev` 에 머지되면 자동으로 배포한다.** 개발 중 확인은 로컬(`npm run dev` · `npm run dev:hanbaguni`)에서 한다.

| 항목 | 설정 |
|---|---|
| 프로젝트 | 쇼핑몰마다 하나씩: `saebyeok-mall` · `hanbaguni-mall` (같은 저장소 · 같은 폴더, 환경변수만 다름) |
| Root Directory | `demo-mall` |
| Production Branch | `dev` |
| 환경변수 | 한바구니 프로젝트만 `NEXT_PUBLIC_MALL=hanbaguni` |
| 배포 조건 | [vercel.json](vercel.json)의 `git.deploymentEnabled`: **`dev` 가 아닌 브랜치는 배포를 만들지 않는다** (무료 요금제의 하루 배포 100개 한도를 쓰지 않게. `/` 가 든 브랜치 이름은 `*` 에 걸리지 않는다) |
| 빌드 조건 | [vercel.json](vercel.json)의 `ignoreCommand`: `dev` 도 `demo-mall/` 이 바뀐 머지만 빌드한다 |

새 프로젝트를 처음부터 만들 때:

1. Vercel → **Add New Project** → GitHub 저장소 `NanSoGong` 선택
2. **Root Directory** 를 `demo-mall` 로 지정 (Framework: Next.js 자동 인식)
3. 한바구니 프로젝트만 **Environment Variables** 에 `NEXT_PUBLIC_MALL=hanbaguni` 추가
4. **Settings → Environments → Production → Branch Tracking** 을 `dev` 로 지정
5. Deploy → `https://<프로젝트명>.vercel.app`

- 급하게 손으로 배포해야 하면: `cd demo-mall && npx vercel link --yes --project <프로젝트> && npx vercel deploy --prod`
- **DB** (#482): Vercel 무료 Postgres(Neon). 두 프로젝트가 **같은 DB** 를 쓴다 (표에 `mall` 칸). 접속 주소는 Vercel 환경변수 `DATABASE_URL` 에만 둔다 (공개 저장소라 코드에 넣지 않는다). 없으면 `/api/*` 가 503 이고 로그인 · 장바구니 · 주문이 되지 않는다.
  1. Vercel → Storage → Neon Postgres 만들기 → 두 프로젝트(`saebyeok-mall` · `hanbaguni-mall`)에 연결 (`DATABASE_URL` 이 생긴다)
  2. 표 만들기 · 시연 계정 넣기: `cd demo-mall && npx vercel link --yes --project saebyeok-mall && npx vercel env pull .env.local && npm run db:setup`
  3. 다시 배포 (환경변수는 다음 배포부터 반영된다)
- **난소공 연결 환경변수** (두 프로젝트 모두). 앞의 셋 중 하나라도 없으면 `/api/connect/*` 는 503 이다. 기본값은 개발 서버(`npm run dev`)에서만 쓴다. Vercel · `npm run start` 처럼 production 으로 도는 곳은 값을 꼭 넣어야 한다.

  | 이름 | 뜻 | 로컬 기본값 |
  |---|---|---|
  | `CONNECT_SIGNING_KEY` | code · 연결 토큰 서명 키 (`openssl rand -base64 32`) | `local-connect-signing-key` |
  | `NANSOGONG_CLIENT_SECRET` | 난소공 서버와 나눠 가진 비밀값. 난소공 `MALL_CONNECT_CLIENT_SECRET` 과 같은 값 | `local-mall-connect-secret` |
  | `NANSOGONG_REDIRECT_URIS` | 돌려보낼 수 있는 난소공 콜백 주소 (쉼표로 여럿, 정확히 같아야 함). 결제 후 돌아갈 주소도 이 주소들의 출처만 받는다 | `http://localhost:5173/settings/integrations/malls/{saebyeok,hanbaguni}/callback` |
  | `CONNECT_TOKEN_TTL_HOURS` | 연결 기간 (선택) | `168` (7일) |
- 검색엔진 수집은 막아 두었다 (`robots: noindex`).
