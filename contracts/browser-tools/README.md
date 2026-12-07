# 브라우저 도구 계약 (#461 · #462)

AI 워커(`ai/tests/test_browser_contracts.py`)와 실행기(`ai/tests/test_executor_api.py`)의 테스트가 이 폴더의 예시로 모양을 검증합니다. 실행기 테스트는 AI 워커의 실제 클라이언트 · 조작 루프로 실행기 API 를 불러 주문서 도착까지 확인합니다 (가짜 쇼핑몰 · 가짜 선택기). 칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고칩니다.

AI 워커가 실행기의 브라우저를 직접 조작하는 HTTP API 입니다 (#457 결정 7 · 8, [AI 규칙 도구 권한 · 승인](../../docs/rules/ai.md#도구-권한--승인)). Spring 이 실행기에 보내는 명령 · 결과는 [실행기 계약](../executor/README.md)이 따로 정합니다. 이 API 는 그 명령 하나를 처리하는 동안에만 쓸 수 있습니다.

| 파일 | 내용 |
|---|---|
| `request.open.json` | 쇼핑몰 안 화면 열기 |
| `request.type.json` | 입력칸에 글 넣기 |
| `request.finish.json` | 조회 · 검색 명령 끝내기 (지금 화면이 답) |
| `response.page.json` | 행동 뒤 화면 글 (장바구니, 이름 · 주소를 가린 상태) |
| `response.checkout-created.json` | [주문하기]로 주문서가 만들어져 명령이 끝남 |
| `error.outside-mall.json` | 갈 수 없는 화면 |
| `error.step-limit.json` | 행동 횟수 · 시간 상한을 넘어 명령이 끝남 |

## 흐름

1. Spring 이 실행기에 명령(`LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` · `CREATE_CHECKOUT`)을 보낸다. 실행기는 `202` 로 답한 뒤 쇼핑몰에 로그인한 브라우저를 그 명령용으로 하나 띄운다.
   - 로그인(최대 25초) 중에 온 요청은 로그인을 기다린다. 10초가 지나도 로그인 중이면 502 `PAGE_ERROR` 로 답한다 (워커는 같은 요청을 다시 보낸다). 로그인에 실패하면 409 `COMMAND_FINISHED` 다.
   - 기다린 시간과 로그인 중에 받은 `PAGE_ERROR` 는 [상한](#상한)에 넣지 않는다. 행동 횟수 · 시간은 로그인을 마친 때부터 센다.
2. Spring 은 그 명령 하나에만 쓰는 **명령 전용 토큰**을 AI 워커에 준다. AI 워커는 이 토큰으로 아래 API 를 바로 부른다 (클릭마다 Spring 을 거치지 않는다).
3. AI 워커는 화면 글을 읽고 다음 행동을 고르고, 실행기는 행동마다 바뀐 화면 글을 돌려준다.
4. 명령이 끝나면(아래 [명령 끝내기](#명령-끝내기)) 실행기가 **고정 코드로** 결과를 만들어 Spring 에 보고하고 브라우저를 닫는다. AI 가 말한 값을 결과로 쓰지 않는다.

- AI 워커가 명령 번호 · 토큰을 받는 방법 (#408)
  - `CREATE_CHECKOUT`: 실행기가 명령에 `202` 로 답하면 Spring 이 새 AI 작업을 시작한다. 작업 `params` 에는 `commandId` 만 있다
  - `LOOKUP_PRODUCT` · `SEARCH_PRODUCTS`: 이미 돌고 있는 발주 제안 작업의 워커가 조작한다. 상품 확인 요청(`POST /internal/ai-jobs/{jobId}/purchase-lookups`)이 `202 { commandId }` 로 답하고, 조작을 마친 뒤 `GET …/purchase-lookups/{commandId}` 로 실행기가 보고한 결과를 받는다
  - 토큰은 `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` 으로 받는다. 워커는 토큰을 메모리에만 두고 체크포인트 · 그래프 상태 · 추적에 넣지 않는다
- 가정: 실행기 주소는 AI 워커 설정으로 둔다 (배치 #467).
- `LIST_ORDERS` 는 고정 코드로만 처리해서 이 API 를 쓰지 않는다.

## 요청

`POST /commands/{commandId}/browser`

| 헤더 | 값 |
|---|---|
| `X-Command-Token` | 명령 전용 토큰. Spring 이 명령마다 발급하고 명령 만료(`expiresAt`) + 10분까지 유효하다 ([실행기 계약 주고받기](../executor/README.md#주고받기)). 그 명령 · 그 매장 · 그 쇼핑몰에만 쓴다 |

본문: `{ action, path, ref, text }`. 키는 camelCase 이고, 값이 없는 칸도 키는 항상 있고 `null` 이다.

| `action` | 쓰는 칸 | 뜻 |
|---|---|---|
| `open` | `path` | 그 쇼핑몰 안의 화면을 연다. `path` 는 `/` 로 시작하는 경로 · 쿼리다 (예: `/search?sword=원두`). 쇼핑몰 주소는 실행기가 붙인다. 전체 주소(`https://…`)는 받지 않는다 |
| `click` | `ref` | 화면 글의 그 요소를 누른다 |
| `type` | `ref` · `text` | 입력칸의 글을 `text` 로 바꾼다 (1 ~ 100자). 엔터는 누르지 않는다. 선택칸(화면 글의 `combobox`)이면 `text` 와 이름이 같은 항목을 고른다 (예: `홀빈 (22,000원)`. 선택칸의 항목에는 `ref` 가 없어 누를 수 없다). 같은 이름이 없으면 끝 괄호(가격)를 뺀 이름이 같은 항목이 하나뿐일 때 그 항목을 고른다 (`홀빈` → `홀빈 (22,000원)`) |
| `read` | — | 지금 화면 글을 다시 읽는다 |
| `finish` | — | 조회 · 검색 명령에서 "지금 화면이 답"이라고 알린다. `CREATE_CHECKOUT` 에서는 받지 않는다 (400) |

- `ref` 는 바로 앞 응답의 화면 글에 있는 값만 쓴다. 화면이 바뀌면 `ref` 도 바뀐다. 값은 영문 · 숫자다 (`e12` · `f1e9` 등. 모양에 뜻을 두지 않는다).
- 결제하는 행동은 없다. 결제 화면(`/order/checkout/process/…`)은 열 수 없고, 주문서 화면에 가면 명령이 끝난다.

## 응답

`200`: `{ commandId, page, steps, finished }`

| 칸 | 값 |
|---|---|
| `page` | `{ url, title, text }`. `finished` 가 `true` 면 `null` |
| `page.text` | 화면 글 (접근성 트리, Playwright 의 AI 용 화면 글). 줄마다 `- 역할 "이름" [ref=e12]` 이고, 묶음 · 문단을 포함한 요소마다 `ref` 가 붙는다 (선택칸의 항목에는 없다). 링크 아래에는 가는 곳이 `- /url: /cart` 줄로 붙는다. 개인정보는 가린 뒤 담는다 ([가리기](#가리기)) |
| `steps` | `{ used, limit, secondsLeft }`. 이번 행동까지 쓴 횟수 · 상한 · 남은 시간(초) |
| `finished` | 명령이 끝났으면 `true`. 그 뒤 요청은 409 `COMMAND_FINISHED` |

- 행동마다 바뀐 화면 글을 돌려주므로 행동 뒤에 `read` 를 따로 부르지 않아도 된다.
- 화면 사진은 보내지 않는다.

## 갈 수 있는 화면

데모 쇼핑몰([demo-mall](../../demo-mall/README.md)) 기준이다. 그 밖의 화면 · 다른 주소로 가는 `open` · `click` 은 막고 403 `OUTSIDE_MALL` 을 준다 (화면은 그대로).

| 화면 | 경로 | 비고 |
|---|---|---|
| 메인 · 검색 | `/main` · `/search?…` | |
| 상품 상세 | `/goods/{상품번호}` | |
| 장바구니 | `/cart` | 배송지가 보여 가린다 |
| 주문서 | `/order/checkout/{checkoutId}` | `click` 으로만 도착한다. 도착하면 명령이 끝나고 화면 글은 주지 않는다 |

- 로그인 · 회원가입 · 마이페이지(`/member/…` · `/mypage/…`), 결제 화면(`/order/checkout/process/…`), 난소공 연결 화면(`/connect/…`)은 열 수 없다. 로그인은 실행기가 연결 토큰으로 미리 해 둔다 ([쇼핑몰 연결 계약](../mall-connect/README.md)).

### 조회 · 검색 명령에서 막는 행동

승인 전의 조회 · 검색(`LOOKUP_PRODUCT` · `SEARCH_PRODUCTS`)은 쇼핑몰 상태를 바꾸지 않는다. 실행기는 명령 종류를 보고 아래 행동을 403 `ACTION_NOT_ALLOWED` 로 막는다 (화면은 그대로, 명령은 계속).

| 막는 행동 | 예 |
|---|---|
| 장바구니 화면 열기 | `open` `/cart`, 머리말 장바구니 링크 누르기 |
| 장바구니에 넣기 · 바로 사기 | [장바구니 담기] · [구매하기] |
| 주문서 만들기 | [주문하기] |
| 장바구니 수량 바꾸기 · 삭제 | 장바구니 줄의 수량올리기 · 수량내리기 · 삭제 |

- 상품 화면의 수량 조절처럼 화면 안에서만 바뀌고 쇼핑몰에 저장되지 않는 행동은 막지 않는다.
- 실행기는 명령이 끝날 때 장바구니가 처음과 같은지 확인하고, 다르면 그 명령을 `FAILED` · `LOOKUP_ERROR` 로 보고한다 (막지 못한 경우를 놓치지 않게).

## 가리기

실행기가 화면 글을 돌려주기 전에 가리고, AI 워커가 모델에 보내기 전에 한 번 더 가린다 ([AI 규칙 인증 · 입력 데이터](../../docs/rules/ai.md#인증--입력-데이터)).

| 대상 | 바꾸는 글 | 예 |
|---|---|---|
| 로그인한 계정 이름 (머리말 "○○님" 등) | `[이름]` | `link "[이름]님" [ref=e4]` |
| 전화번호 | `[전화번호]` | `010-1234-5678` → `[전화번호]` |
| 주소 · 상세 주소 | `[주소]` | 장바구니 배송지 |

- 주문서 화면은 주문자 · 받는 분 · 배송지가 모두 보이므로 글을 통째로 주지 않는다. 주문서는 실행기 고정 코드가 승인 범위와 대조한다.
- 추적(LangSmith)에는 가린 글만 남긴다.

## 상한

실행기는 명령마다 행동 횟수 · 시간을 센다. 모든 요청(`read` 와 오류 응답 포함, 토큰 오류 제외)이 한 번이다. 상한을 넘는 요청이 오면 그 명령을 끝내고 409 `STEP_LIMIT` 을 주며, Spring 에는 `FAILED` · `STEP_LIMIT` 로 보고한다. AI 워커도 같은 값으로 미리 멈춘다.

| 명령 | 시작값 (설정으로 바꾼다) |
|---|---|
| `LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` | 20번 · 120초 |
| `CREATE_CHECKOUT` | 60번 · 300초 |

## 명령 끝내기

| 명령 | 끝나는 때 | 실행기가 만드는 결과 |
|---|---|---|
| `LOOKUP_PRODUCT` | `finish` 를 받았을 때 지금 화면이 `/goods/{payload.productId}` | 그 화면을 고정 코드로 읽어 [실행기 계약](../executor/README.md#data-모양)의 상품 모양. 상품이 없다는 화면이면 `FAILED` · `PRODUCT_NOT_FOUND` |
| `SEARCH_PRODUCTS` | `finish` 를 받았을 때 지금 화면이 검색어 `payload.keyword` 의 검색 결과 | 그 화면의 상품 목록 (0건이면 빈 목록) |
| `CREATE_CHECKOUT` | `click` 으로 주문서 화면에 도착 | 주문서를 승인 범위와 대조한 결과 (주문서 또는 `SCOPE_MISMATCH`) |

- `finish` 를 받았는데 지금 화면이 답이 될 수 없으면 400 `NOT_ANSWER_PAGE` 를 주고 명령은 계속된다.
- 끝난 뒤 실행기는 결과를 Spring 에 보내고 브라우저 임시 파일을 지운다.
- 로그인이 풀리면 명령을 끝내고 Spring 에 `NEEDS_AUTH` 로 보고한다. AI 워커는 409 `COMMAND_FINISHED` 를 받는다.

## 오류

본문: `{ code, message, finished }`. `message` 는 개발자용 한 줄이고 화면 글 · 개인정보를 담지 않는다. 예외: 선택칸에 없는 항목이면 `REF_NOT_FOUND` 의 `message` 에 그 선택칸의 항목 이름을 가린 뒤 담는다 (AI 워커가 다시 고를 수 있게. 최대 300자).

| 상태 | `code` | 뜻 | 명령 |
|---|---|---|---|
| 400 | `INVALID_ACTION` | 본문 모양이 틀림 (모르는 `action`, 필요한 칸 없음, `CREATE_CHECKOUT` 에 `finish`) | 계속 |
| 400 | `NOT_ANSWER_PAGE` | `finish` 했는데 지금 화면이 답이 아님 | 계속 |
| 401 | `INVALID_COMMAND_TOKEN` | 토큰이 없거나 틀리거나 만료됨, 다른 명령의 토큰 | 상관없음 |
| 403 | `OUTSIDE_MALL` | 갈 수 없는 화면 ([갈 수 있는 화면](#갈-수-있는-화면)) | 계속 |
| 403 | `ACTION_NOT_ALLOWED` | 조회 · 검색 명령에서 장바구니 · 주문을 바꾸는 행동 ([막는 행동](#조회--검색-명령에서-막는-행동)) | 계속 |
| 404 | `REF_NOT_FOUND` | 지금 화면에 그 `ref` 가 없음 (바로 앞 응답의 화면 글에 없는 값 포함). 그 요소로는 할 수 없는 행동도 같다: 누를 수 없는 상태(비활성), 글을 넣을 수 없는 요소에 `type`, 선택칸에 없는 항목 이름. `read` 로 다시 읽는다 | 계속 |
| 409 | `STEP_LIMIT` | 상한을 넘어 명령을 끝냄 | 끝남 |
| 409 | `COMMAND_FINISHED` | 이미 끝난 명령 (끝내기 · 상한 · 만료 · 로그인 풀림 · 처음 로그인 실패) | 끝남 |
| 502 | `PAGE_ERROR` | 쇼핑몰 화면을 열지 못함 (아래), 또는 아직 로그인 중 ([흐름](#흐름) 1) | 계속 |

- `finished` 는 이 오류 뒤 명령이 끝났는지다 (`STEP_LIMIT` · `COMMAND_FINISHED` 만 `true`).
- `PAGE_ERROR` 는 행동을 했는지 보장하지 않는다. `open` · `read` · `type`(값을 바꿔 넣기) · `finish` 는 다시 보내도 결과가 같아 그대로 다시 보낸다. **`click` 은 반영됐을 수 있으므로 다시 보내지 않는다.** `read` 로 지금 화면(장바구니 개수 등)을 확인한 뒤 다시 누를지 정한다 ([장바구니 담기]가 두 번 반영되지 않게).
