# mock — 외부 연동 목업 서버 (WireMock)

`docker compose up -d` 를 하면 PostgreSQL · Redis 와 함께 **http://localhost:8089** 에 뜹니다.
API 키가 없어도, 실제 POS · 거래처가 없어도 팀원 모두가 같은 응답으로 개발 · 테스트할 수 있게 하는 것이 목적입니다.

| 경로 | 흉내 내는 대상 | 요구사항 | 실제 서비스 |
|---|---|---|---|
| `/nts/v1/status`, `/nts/v1/validate` | 국세청 사업자 상태조회 · 진위확인 | 구현-1-2 | 공공데이터포털 `api.odcloud.kr/api/nts-businessman/v1` |
| `/kma/getVilageFcst`, `/kma/getUltraSrtNcst`, `/kma/getMidLandFcst` | 기상청 단기예보 · 초단기실황 · 중기육상예보 | 구현-1-13 | 공공데이터포털 `apis.data.go.kr/1360000/VilageFcstInfoService_2.0` |
| `/kakao/v2/local/search/address.json` | 주소 → 위경도 | 구현-1-13 | 카카오 `dapi.kakao.com/v2/local/search/address.json` |
| `/holiday/getRestDeInfo` | 특일 정보(공휴일) | 구현-2-5 | 공공데이터포털 `apis.data.go.kr/B090041/openapi/service/SpcdeInfoService` |
| `/tour/searchFestival2` | 한국관광공사 주변 행사 조회 원천 | 구현-2-5 | 공공데이터포털 `apis.data.go.kr/B551011/KorService2` |
| `/naver/v1/datalab/search` | 네이버 데이터랩 검색어 트렌드 | 구현-4-5 | NAVER API HUB `naverapihub.apigw.ntruss.com/search-trend/v1/search` |
| `/pos/v1/menus`, `/pos/v1/orders` | POS 시뮬레이터 (메뉴 · 주문). 서버의 메뉴 불러오기는 토스 카탈로그로, 판매 수집은 토스 주문 조회로 옮겼고, `/pos/v1/menus` 는 연결 상태 확인(`/api/ping`)만 쓴다. 쿠폰은 POS 등록 대신 토스 POS 플러그인이 받아 간다 (#393) | 구현-1-7, 1-9, UF-07 | MVP 는 목업 |
| `/tossplace/api-public/openapi/v1/merchants/{merchantId}`, `…/catalog/items?page=&size=` | 토스플레이스 Open API 매장 조회 · 카탈로그 상품 (헤더 `x-access-key` · `x-secret-key` 필요). 카탈로그는 1페이지에 상품 5개(시뮬레이터 메뉴와 같은 이름 · 옵션), 2페이지부터 빈 목록. 서버는 이름을 메뉴 코드로 쓴다 | UF-03, 구현-1-14, #351, #344 | `open-api.tossplace.com/api-public/openapi/v1` |
| `/tossplace/api-public/openapi/v1/merchants/{merchantId}/order/orders/by-cursor` | 토스 주문 커서 조회. 기본 목업은 빈 목록으로 응답한다 | #352, #358 | `open-api.tossplace.com/api-public/openapi/v1` |
| `/supplier/v1/products`, `/orders`, `/orders?idempotencyKey=`, `/claims` | 가상 거래처 (품목 · 발주 · 키로 주문 찾기 · 정정 요청) | 구현-1-10, 3-9, 3-11, 3-14 | MVP 는 목업 |
| `/mydata/v1/transactions` | 마이데이터 계좌 거래내역 | 구현-1-8 | MVP 는 목업 |
| `/shop/v1/products`, `/shop/v1/orders` | 목업 쇼핑몰 (상품 조회 · 검색 · 주문 · 주문 내역). 실행기가 조작할 쇼핑몰 | #38, 구현-3-9 ~ 3-14 | 쿠팡 (실행기 방식 미정) |

> POS · 거래처 · 마이데이터의 요청/응답 모양은 **팀이 정할 계약의 초안**입니다. 그 연동을 맡은 백엔드 담당이 바꾸면 이 폴더의 JSON 도 함께 바꿔 PR 로 올립니다 (목업 서버 운영은 인프라 담당).

## 일부러 실패시키기 (예외 흐름 개발용)

| 상황 | 방법 | 확인할 요구사항 |
|---|---|---|
| 폐업 사업자 | `b_no` = `9999999999` | 구현-1-2 휴폐업 차단 |
| 휴업 사업자 | `b_no` = `7777777777` | 구현-1-2 |
| 진위확인 불일치 | `b_no` = `8888888888` | 구현-1-2 |
| 기상청 장애 | `nx=0` | 구현-1-13 마지막 값 표시 |
| 데이터랩 인증 실패 | `X-NCP-APIGW-API-KEY-ID` 또는 `X-NCP-APIGW-API-KEY` 헤더 빼기 | 키 누락 처리 |
| 발주 품절 | 헤더 `X-Mock-Scenario: out-of-stock` | 구현-3-9 신규 판매처 탐색 |
| 발주 일부만 접수 | 헤더 `X-Mock-Scenario: partial` | 구현-6-6 부분 성공 |
| 응답 30초 지연 | 헤더 `X-Mock-Scenario: timeout` (발주 · 쿠폰 등록) | 구현-6-6 '결과 확인 중' |
| 발주 결과 확인: 주문 없음 | `GET /supplier/v1/orders?idempotencyKey=` 에 헤더 `X-Mock-Scenario: none` (헤더가 없으면 그 키로 접수된 주문 1건) | #408 결과 불명 → 주문이 들어가지 않음 |
| POS 미지원 쿠폰 조건 | 헤더 `X-Mock-Scenario: unsupported` | UF-07 미지원 안내 |
| 멱등 키 누락 | `Idempotency-Key` 헤더 빼기 (발주 · 쿠폰 등록) | 구현-3-11 중복 전송 방지 |
| 토스 POS 앱 사용 안 켬 · 없는 매장 · 토스 장애 | 토스 매장 조회의 `merchantId` = `403` · `404` · `500` | UF-03 연결 실패 안내 |
| 쇼핑몰 시나리오 | 아래 [목업 쇼핑몰](#목업-쇼핑몰) 표 | #38 ~ #40 |

## 목업 쇼핑몰

`/shop/v1` 은 실행기가 조작할 쇼핑몰(쿠팡 등)을 흉내 냅니다. 가상 거래처(`/supplier/v1`)와 별개입니다. 응답 칸 이름 · 모양은 **실행기 계약의 초안**이고, 실행기 형태가 정해지면 바뀔 수 있습니다 ([아키텍처 미정 사항](../docs/rules/architecture.md#미정-사항)).

| 경로 | 기본 응답 |
|---|---|
| `GET /shop/v1/products/{productId}` | 200. `P-1001` 원두 1kg(주 거래 상품) · `P-1002` 우유 1L×10 · `P-2001` · `P-2002` 대안 원두. 그 밖의 ID는 404 `PRODUCT_NOT_FOUND` |
| `GET /shop/v1/products?keyword=` | 200. 검색어에 `우유` · `원두` 가 있으면 한바구니의 그 상품 3개, 그 밖은 0개 (`shop-demo.json`). `keyword` 가 없으면 400 `KEYWORD_REQUIRED` |
| `POST /shop/v1/orders` | 201. 요청의 `items[{ productId, optionId, qty }]` 를 그대로 돌려주고, 결제 금액은 요청의 `checkoutTotalAmount`(주문서에서 확인한 최종 금액). 칸이 빠지면 400 `INVALID_ORDER` |
| `GET /shop/v1/orders` | 200. 지난 주문 1건 |

- **데모 상품** (`mappings/shop-demo.json`): 데모 쇼핑몰([demo-mall](../demo-mall/src/data/products.js))에 실제로 있는 상품 · 판매자만 둡니다. 데모 데이터의 원두 · 우유 지정 상품(새벽곳간 `5100201` 하우스 블렌드 원두 1kg · `5100102` 무항생제 우유 1L), 시연 매장 모닝컵의 지정 상품(`5100501` 바닐라 시럽 1L · `5100702` 1등급 대란 30구 · `5101001` 복숭아 아이스티 파우더 1kg · `5100305` 수제 딸기청 1kg)과 검색 결과로 나오는 한바구니 대안 상품(`6100xxx`)을 조회할 수 있습니다. 쇼핑몰마다 주소를 나누지 않아 어느 쇼핑몰로 조회해도 같은 상품이 나옵니다. 데모 쇼핑몰 상품을 바꾸면 이 파일도 같이 고칩니다.
- `P-xxxx` 상품 · 시나리오(`shop.json`)는 실행기 계약 · AI 테스트용 고정 예시입니다 (AI 테스트의 가짜 실행기가 같은 상품을 씁니다). 데모 데이터는 이 상품을 쓰지 않습니다.
- 주문 접수(`orderStatus`) · 결제(`paymentStatus`) · 배송(`deliveryStatus`)을 다른 칸으로 나눕니다 ([도메인 규칙 주문 · 결제 · 입고 결과](../docs/rules/domain.md#주문--결제--입고-결과)).
- 주문 API에는 `Idempotency-Key` 가 **없습니다.** 실제 쇼핑몰도 같은 주문을 두 번 보내면 두 번 주문됩니다. 중복은 주문 내역을 먼저 조회해서 막습니다 ([AI 규칙 상태 저장 · 재개](../docs/rules/ai.md#상태-저장--재개)).
- 목업은 상태를 기억하지 않습니다. 주문을 보내도 주문 내역은 바뀌지 않으므로, 주문 뒤 조회는 같은 시나리오 헤더로 호출합니다.
- 시각(`orderedAt`)은 UTC(`Z`)로 나옵니다.

헤더 `X-Mock-Scenario` 로 고릅니다.

| 시나리오 | 적용 경로 | 응답 | 확인할 것 |
|---|---|---|---|
| `auth-required` | 모든 `/shop/v1` | 401 `AUTH_REQUIRED` | 재인증 대기. 품절 · 거래 불가가 아니다 ([도메인 규칙 발주 · 구매](../docs/rules/domain.md#발주--구매)) |
| `session-expired` | 모든 `/shop/v1` | 401 `SESSION_EXPIRED` | 위와 같음 |
| `lookup-error` | 모든 `/shop/v1` | 503 `LOOKUP_ERROR` | 대기 후 재시도. 품절이 아니다 |
| `out-of-stock` | `products/P-1001` · 검색 | 200 + `P-1001` 만 `inStock: false` | 품절이 **확인됐을 때만** 대안 탐색 |
| `price-changed` | `products/P-1001` · 검색 | 200 + `P-1001` 가격 23,000 → 27,000 | 승인 범위와 달라 다시 승인 |
| `partial` | `POST orders` | 201 `PARTIALLY_ORDERED`, `P-1002` 만 `FAILED` | 성공 범위 보존, 실패 범위만 처리 |
| `partial` | `GET orders` | 200, 위 주문 `ORD-PARTIAL01` | |
| `unknown` | `POST orders` | 202 `PROCESSING` · `paymentStatus: PENDING` | `CHECKING` 유지. `PAID` 로 바꾸지 않는다 |
| `unknown` | `GET orders` | 200, 위 주문이 아직 `PENDING` | 결과가 나올 때까지 확인 계속 |
| `response-lost` | `POST orders` | 응답 없이 연결이 끊김 | 실패로 단정하지 않고 주문 내역부터 조회 |
| `response-lost` | `GET orders` | 200, 끊긴 주문 `ORD-LOST0001` 이 들어가 있음 | 재주문하지 않음 |
| `none` | `GET orders` | 200, 0건 | 주문이 실제로 안 들어간 경우 |

- `partial` · `unknown` · `response-lost` 의 주문은 **요청과 무관하게 고정 예시**입니다. 주문 내역과 맞춰 보는 테스트는 그 예시와 같은 주문을 보냅니다.
  - `partial`: `P-1001`/`OPT-WHOLE` 1개 + `P-1002`/`OPT-DEFAULT` 1개 → `P-1001` 만 주문, 결제 26,000원
  - `response-lost`: `P-1001`/`OPT-WHOLE` 1개, 결제 26,000원 (상품 23,000 + 배송비 3,000)

## 사용법

네이버 트렌드 목업은 API HUB 인증 헤더 두 개를 확인하고, 요청한 모든 검색어 묶음·검색어를 돌려준다. 일간은 시작일, 주간은 그 주 월요일, 월간은 그 달 1일에 지수 `100`인 점 하나를 반환하는 시연 예시다. 실제 검색량·관심도 판단에 사용하지 않는다. 기본 앱은 설정된 실제 키가 있어도 목업에 가짜 인증 정보만 보낸다. 조회 계약은 [메뉴 검색 관심도](../docs/rules/backend.md#메뉴-검색-관심도-조회)를 따른다.

- 등록된 스텁 목록: http://localhost:8089/__admin/mappings
- 받은 요청 기록 (내 서버가 무엇을 보냈는지 확인): http://localhost:8089/__admin/requests
- 스텁을 고친 뒤 반영: `docker compose restart mock`
- 진짜 API 로 바꾸기: `.env` 에서 해당 `*_BASE_URL` 과 키를 넣는다 (`.env.example` 참고)

날씨 API의 기본 목업은 어떤 주소에도 서울시청 격자를 반환하며 응답에 `mock: true`가 표시됩니다. 실제 매장 위치·날씨 검증에는 사용하지 않습니다. 단기예보는 요청한 발표일·시각과 현재 이후 예보 시각으로 응답합니다. 실제 연동 설정과 오류 계약은 [백엔드 날씨 계약](../docs/rules/backend.md#매장-날씨-조회)을 따릅니다.

공휴일 API의 목업은 `serviceKey=mock-key`, `_type=json`, 두 자리 `solMonth`로 요청합니다. 2026년 12월은 단건 객체(기독탄신일), 3월은 복수 배열(삼일절·대체공휴일), 그 밖의 조회는 0건 예시를 반환합니다. 다른 달의 0건은 실제 공휴일이 없다는 뜻이 아닙니다. 앱 응답의 `mock=true`로 예시임을 구분하며 실제 달력은 특일 정보 API로 검증합니다. 계약은 [홈 공휴일 조회](../docs/rules/backend.md#홈-공휴일-조회)를 따릅니다.

행사 목업은 요청한 월의 예시 4건(서울시청 주변 2건·부산 1건·좌표 미제공 1건)을 반환합니다. 실제 행사·관객 수·매출 증가율을 뜻하지 않습니다. 카카오 목업과 함께 사용할 때만 `mock=true`로 반환하고, 실제 연동은 `TOUR_BASE_URL`·TourAPI 승인을 받은 기존 `DATA_GO_KR_SERVICE_KEY`·카카오 설정을 준비합니다. 계약은 [홈 주변 행사 조회](../docs/rules/backend.md#홈-주변-행사-조회)를 따릅니다.
