# demo-mall (새벽곳간 · 한바구니)

난소공의 AI 발주(Playwright 실행기)가 실제로 접속해 주문할 **시연용 가상 쇼핑몰**이다. 코드 하나로 쇼핑몰 두 개를 만든다. 빌드할 때 환경변수 `NEXT_PUBLIC_MALL` 로 고른다.

| 쇼핑몰 | `NEXT_PUBLIC_MALL` | 참고한 곳 | 성격 | 로컬 주소 | 배포 주소 (Vercel 프로젝트) |
|---|---|---|---|---|---|
| 새벽곳간 | (없음) | 컬리 ([분석](docs/kurly-analysis.md)) | 직매입 · 새벽배송. 배송비 한 가지 규칙 (3,000원, 4만 원 이상 무료) | http://localhost:3100 | https://saebyeok-mall-lilac.vercel.app (`saebyeok-mall`) |
| 한바구니 | `hanbaguni` | 11번가 ([분석](docs/11st-analysis.md)) | 오픈마켓. **판매자 6곳**, 판매자별 배송비 · 도착일, 같은 상품을 여러 판매자가 판매, 광고 상품 | http://localhost:3200 | https://hanbaguni-mall.vercel.app (`hanbaguni-mall`) |

- 참고한 곳의 이름 · 로고 · 색 · 글꼴 · 상품 사진은 쓰지 않는다. 구조와 흐름만 따른다.
- 실제 결제 · 배송은 없다. 결제수단은 선택만 하고, 결제 화면에서 승인 버튼을 누르면 결제 완료가 된다.
- 상품: 카페 재료 10종(우유 · 원두 · 딸기 · 휘핑크림 · 바닐라시럽 · 버터 · 계란 · 크림치즈 · 콜드브루 · 아이스티) × 10개 ([src/data/products.js](src/data/products.js)). 한바구니는 상품마다 판매자 1곳 + 재료별 앞쪽 3개 상품은 판매자 3곳이 팔아서 160개다.
- 시연 계정: `cafe01` / `demo1234` (두 쇼핑몰 같음)

## 실행

```bash
cd demo-mall
npm ci
npm run dev                # 새벽곳간 http://localhost:3100
npm run dev:hanbaguni      # 한바구니 http://localhost:3200 (동시에 띄워도 된다)
npm run build              # 새벽곳간 배포 전 확인
npm run build:hanbaguni    # 한바구니 배포 전 확인
npm test                   # 단위 테스트 (장바구니 합치기 · 결제 수량 빼기 · returnUrl 검증, node:test)
```

## 구조

| 위치 | 내용 |
|---|---|
| [src/mall/config.js](src/mall/config.js) | 쇼핑몰 고르기 (`MALL_ID` · 이름 · 기본 결제수단) |
| [src/app/globals.css](src/app/globals.css) | 색 · 글꼴. 한바구니는 `:root[data-mall='hanbaguni']` 에서 같은 색 이름의 값만 바꾼다 |
| `src/app/`, `src/components/` | 새벽곳간 화면 + 두 쇼핑몰이 같이 쓰는 화면 (장바구니 · 주문서 · 결제 · 마이페이지) |
| [src/malls/hanbaguni/](src/malls/hanbaguni/) | 한바구니 전용 화면 (머리말 · 메인 · 검색 목록형 · 상품 상세 · 로그인) |
| [src/lib/store.js](src/lib/store.js) | 가짜 백엔드 (회원 · 장바구니 · 주문서 · 주문). 배송비는 판매자별로 계산해서 더한다 |

## 화면과 주소 (두 쇼핑몰 같음)

| 화면 | 주소 | 비고 |
|---|---|---|
| 메인 | `/main` | |
| 검색 | `/search?sword=우유&page=1&sorted_type=price_asc` | 새벽곳간 정렬 `new` · `sales` · `benefit` · `price_asc` · `price_desc`, 필터 `category` · `delivery`<br>한바구니 정렬 `price_asc` · `price_desc` · `review` · `new`, 필터 `benefit=free·fast` · `seller=HB01~HB06` · `category` |
| 상품 상세 | `/goods/{상품번호}` | 새벽곳간 `51xxxxx`, 한바구니 `61xxxxx`. 옵션 상품: `5100201` · `6100201`(원두 홀빈 · 분쇄)<br>한바구니는 "이 상품, 다른 판매자도 팔아요" 표가 있다 (예: `6100101`) |
| 장바구니 | `/cart` | 비로그인으로 담고 로그인하면 합쳐진다. 한바구니는 판매자별로 묶고 배송비를 따로 보여 준다 |
| 로그인 | `/member/login?internalUrl=/cart` | 로그인 뒤 `internalUrl` 로 돌아간다 |
| 주문서 | `/order/checkout/{checkoutId}` | **사장님에게 보내는 링크.** 로그인 안 했으면 로그인부터, 다른 계정이면 막힘, 30분 뒤 만료. 한바구니 상품 상세의 [구매하기]는 그 상품만 주문서로 바로 간다 |
| 결제(가짜) | `/order/checkout/process/{toss·kakao-pay·naver-pay·creditcard·phonebill}?orderNo=` | 승인 = 결제 완료, 취소 = 주문서로 |
| 주문 완료 | `/order/checkout/success?orderNo=` | |
| 마이페이지 | `/mypage/order` · `/mypage/address` · `/mypage/payment` | 주문 내역 · 배송지 · 기본 결제수단 |

Playwright가 찾기 쉽도록 버튼 · 입력칸은 화면 문구 그대로 접근성 이름을 가진다 (`getByRole('button', { name: '장바구니 담기' })`, `getByRole('button', { name: /원 주문하기$/ })`).

## 지금 단계의 한계

- 상태(회원 · 장바구니 · 주문서 · 주문)를 **브라우저 저장소(localStorage)** 에 둔다. 같은 브라우저 안에서만 이어진다.
- 그래서 서버의 Playwright가 만든 주문서 링크를 **사장님 폰에서 열면 아직 보이지 않는다.** 다음 단계에서 [src/lib/store.js](src/lib/store.js)의 함수(`addToCart` · `proceedToCheckout` · `placeOrder` · `completePayment`)를 같은 이름의 `/api` 호출로 바꾸고 DB에 저장해야 한다.
- 난소공 계정 연결(연결 토큰) · 결제 완료 후 `returnUrl` 로 돌려보내기 · 주문 내역 조회 API는 아직 없다. 주문서에는 `returnUrl` 칸만 있다.

## 배포 (Vercel)

**`dev` 에 머지되면 자동으로 배포한다.** 개발 중 확인은 로컬(`npm run dev` · `npm run dev:hanbaguni`)에서 한다.

| 항목 | 설정 |
|---|---|
| 프로젝트 | 쇼핑몰마다 하나씩: `saebyeok-mall` · `hanbaguni-mall` (같은 저장소 · 같은 폴더, 환경변수만 다름) |
| Root Directory | `demo-mall` |
| Production Branch | `dev` |
| 환경변수 | 한바구니 프로젝트만 `NEXT_PUBLIC_MALL=hanbaguni` |
| 빌드 조건 | [vercel.json](vercel.json)의 `ignoreCommand`: **`dev` 가 아닌 브랜치는 빌드하지 않는다.** `dev` 도 `demo-mall/` 이 바뀐 머지만 빌드한다 |

새 프로젝트를 처음부터 만들 때:

1. Vercel → **Add New Project** → GitHub 저장소 `NanSoGong` 선택
2. **Root Directory** 를 `demo-mall` 로 지정 (Framework: Next.js 자동 인식)
3. 한바구니 프로젝트만 **Environment Variables** 에 `NEXT_PUBLIC_MALL=hanbaguni` 추가
4. **Settings → Environments → Production → Branch Tracking** 을 `dev` 로 지정
5. Deploy → `https://<프로젝트명>.vercel.app`

- 급하게 손으로 배포해야 하면: `cd demo-mall && npx vercel link --yes --project <프로젝트> && npx vercel deploy --prod`
- DB를 붙이면 접속 주소는 Vercel 환경변수에만 둔다 (공개 저장소라 코드에 넣지 않는다).
- 검색엔진 수집은 막아 두었다 (`robots: noindex`).
