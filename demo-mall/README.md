# demo-mall (새벽곳간)

난소공의 AI 발주(Playwright 실행기)가 실제로 접속해 주문할 **시연용 가상 쇼핑몰**이다. 컬리의 화면 구성 · 주문 흐름을 참고했다 ([분석 문서](docs/kurly-analysis.md)). 이름 · 로고 · 색 · 상품 사진은 따라 하지 않는다.

- 실제 결제 · 배송은 없다. 결제수단은 선택만 하고, 결제 화면에서 승인 버튼을 누르면 결제 완료가 된다.
- 상품 100개: 카페 재료 10종(우유 · 원두 · 딸기 · 휘핑크림 · 바닐라시럽 · 버터 · 계란 · 크림치즈 · 콜드브루 · 아이스티) × 10개 ([src/data/products.js](src/data/products.js)).
- 시연 계정: `cafe01` / `demo1234`

## 실행

```bash
cd demo-mall
npm ci
npm run dev      # http://localhost:3100
npm run build    # 배포 전 확인
```

## 화면과 주소

| 화면 | 주소 | 비고 |
|---|---|---|
| 메인 | `/main` | |
| 검색 | `/search?sword=우유&page=1&sorted_type=price_asc` | 정렬: `new` · `sales` · `benefit` · `price_asc` · `price_desc`, 필터: `category` · `delivery` |
| 상품 상세 | `/goods/{상품번호}` | 옵션이 있는 상품: `5100201`(원두 홀빈 · 분쇄) |
| 장바구니 | `/cart` | 비로그인으로 담고 로그인하면 합쳐진다 |
| 로그인 | `/member/login?internalUrl=/cart` | 로그인 뒤 `internalUrl` 로 돌아간다 |
| 주문서 | `/order/checkout/{checkoutId}` | **사장님에게 보내는 링크.** 로그인 안 했으면 로그인부터, 다른 계정이면 막힘, 30분 뒤 만료 |
| 결제(가짜) | `/order/checkout/process/{toss·kakao-pay·naver-pay·creditcard·phonebill}?orderNo=` | 승인 = 결제 완료, 취소 = 주문서로 |
| 주문 완료 | `/order/checkout/success?orderNo=` | |
| 마이페이지 | `/mypage/order` · `/mypage/address` · `/mypage/payment` | 주문 내역 · 배송지 · 기본 결제수단 |

Playwright가 찾기 쉽도록 버튼 · 입력칸은 화면 문구 그대로 접근성 이름을 가진다 (`getByRole('button', { name: '장바구니 담기' })`, `getByRole('button', { name: /원 주문하기$/ })`).

## 지금 단계의 한계

- 상태(회원 · 장바구니 · 주문서 · 주문)를 **브라우저 저장소(localStorage)** 에 둔다. 같은 브라우저 안에서만 이어진다.
- 그래서 서버의 Playwright가 만든 주문서 링크를 **사장님 폰에서 열면 아직 보이지 않는다.** 다음 단계에서 [src/lib/store.js](src/lib/store.js)의 함수(`addToCart` · `proceedToCheckout` · `placeOrder` · `completePayment`)를 같은 이름의 `/api` 호출로 바꾸고 DB에 저장해야 한다.
- 난소공 계정 연결(연결 토큰) · 결제 완료 후 `returnUrl` 로 돌려보내기 · 주문 내역 조회 API는 아직 없다. 주문서에는 `returnUrl` 칸만 있다.

## 배포 (Vercel)

이 폴더만 배포한다. 저장소 전체를 배포하지 않는다.

1. Vercel → **Add New Project** → GitHub 저장소 `NanSoGong` 선택
2. **Root Directory** 를 `demo-mall` 로 지정 (Framework: Next.js 자동 인식)
3. **Production Branch** 를 정한다. 시연 주소가 `dev` 를 따라가야 하면 `dev`
4. Deploy → `https://<프로젝트명>.vercel.app`

- [vercel.json](vercel.json)의 `ignoreCommand` 가 `demo-mall/` 이 바뀌지 않은 push는 빌드하지 않게 한다 (백엔드 · 프론트만 바뀐 push).
- 지금은 환경변수가 필요 없다. DB를 붙이면 접속 주소는 Vercel 환경변수에만 둔다 (공개 저장소라 코드에 넣지 않는다).
- 검색엔진 수집은 막아 두었다 (`robots: noindex`).
