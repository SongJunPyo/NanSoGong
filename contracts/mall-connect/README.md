# 쇼핑몰 연결 계약 (#465)

사장님이 데모 쇼핑몰([demo-mall](../../demo-mall/README.md))에서 "난소공과 연결하기"를 허락하면, Spring 이 쇼핑몰이 발급한 **연결 토큰**을 암호화해 Redis 에 두고, 실행기가 명령 전용 토큰으로 그 토큰을 받아 쇼핑몰에 로그인합니다 ([#457](https://github.com/SongJunPyo/NanSoGong/issues/457) 결정 11). 쇼핑몰 비밀번호는 난소공에 들어오지 않습니다.

이 폴더는 **쇼핑몰 ↔ Spring** 과 **실행기 ↔ Spring** 사이의 모양을 정합니다. 사장님 화면 ↔ Spring API 는 [domain.md 쇼핑몰 연결](../../docs/rules/domain.md#쇼핑몰-연결)에 있습니다.

| 파일 | 내용 | 읽는 테스트 |
|---|---|---|
| `token.response.json` | 쇼핑몰 `POST /api/connect/token` 성공 응답 | `IntegrationMallConnectFlowTest` (가짜 쇼핑몰 응답) |
| `executor.mall-session.response.json` | 실행기 `GET /executor/commands/{commandId}/mall-session` 200 | `PurchaseExecutorMallSessionFlowTest` (키 집합 비교) |
| `executor.mall-session.auth-required.json` | 409 연결 안 됨 · 끊음 | 같은 테스트 (`code`) |
| `executor.mall-session.session-expired.json` | 409 연결 만료 | 같은 테스트 (`code`) |
| `executor.invalid-command-token.json` | 401 명령 토큰 오류 | — (필터가 쓰는 고정 본문) |

## 흐름

```
사장님 화면 ── POST /api/stores/{storeId}/integrations/malls/{mallKey}/connect-requests ──▶ Spring
           ◀── { authorizeUrl, expiresAt } (state 는 Redis 10분, 한 번만)
브라우저 ──▶ 쇼핑몰 /connect/authorize?client_id=nansogong&redirect_uri=…&state=…&return_url=…
           (로그인 · 허락) ──▶ redirect_uri?code=…&state=…   (취소: ?error=access_denied&state=…)
콜백 화면 ── POST …/malls/{mallKey}/connections { state, code } ──▶ Spring
                                   Spring ── POST {쇼핑몰}/api/connect/token ──▶ 쇼핑몰
                                   Spring ◀── { accessToken, tokenType, expiresAt, accountRef }
                                   Redis 에 암호문(TTL = expiresAt), integration 행 저장

(#408) Spring 이 명령을 보낼 때 명령 전용 토큰 발급 ─▶ 실행기 · AI 워커
실행기 ── GET /executor/commands/{commandId}/mall-session (X-Command-Token) ──▶ Spring
실행기 ◀── { commandId, commandStoreId, commandType, commandExpiresAt, mallKey, accessToken, expiresAt }
실행기 ──▶ 쇼핑몰 /connect/session#token=…  → 로그인되면 /main 으로 바뀐다
```

## 쇼핑몰 API (데모 쇼핑몰이 제공)

공통: 본문 · 응답은 JSON, 키는 camelCase. 쇼핑몰 설정(서명 키 · 비밀값 · 허용 콜백 주소)이 없으면 503 `{ "error": "not_configured" }`. 오류 본문에 토큰 · code 를 넣지 않습니다.

| API | 본문 | 응답 |
|---|---|---|
| `POST /api/connect/code` | `{ clientId, redirectUri, returnUrl, dryRun }` | 200 `{ code }` (`dryRun: true` 면 `{ ok: true }`) · 400 `{ error: "invalid_request" }` · 401 `{ error: "login_required" }` |
| `POST /api/connect/token` | `{ grantType: "authorization_code", code, redirectUri, clientId, clientSecret }` | 200 `token.response.json` · 400 `{ error: "invalid_request" \| "invalid_grant" }` · 401 `{ error: "invalid_client" }` |
| `POST /api/connect/session` | `{ token }` | 200 `{ loginId, returnUrl }` + 로그인 세션 쿠키 · 401 `{ error: "invalid_token" }` |

- `/api/connect/code` 는 쇼핑몰 허락 화면이, `/api/connect/token` 은 **Spring 서버만**, `/api/connect/session` 은 토큰 로그인 화면이 부릅니다.
- 계정은 쇼핑몰 서버의 로그인 세션(쿠키)으로 정합니다. `code` 를 줄 때와 토큰으로 로그인할 때 `returnUrl` 을 그 계정의 돌아갈 주소로 등록합니다. 결제 완료 화면은 이 주소에 `?checkoutId=` 를 붙여 돌려보냅니다 (demo-mall #482).
- `clientId` 는 `nansogong` 하나입니다. `redirectUri` 는 쇼핑몰 `NANSOGONG_REDIRECT_URIS` 목록과 **정확히 같아야** 합니다. `returnUrl`(결제 뒤 돌아갈 주소)은 그 목록 주소들과 출처가 같아야 합니다.
- `code` 는 5분, 연결 토큰은 기본 7일(`CONNECT_TOKEN_TTL_HOURS`)입니다. 둘 다 그 쇼핑몰(`mall`) 전용이라 다른 쇼핑몰에 내면 거부됩니다.
- `expiresAt` 은 ISO 8601 (UTC `Z`). `accountRef` 는 쇼핑몰 로그인 아이디(100자까지)입니다.
- `tokenType` 은 `Bearer` 만 받습니다. 칸이 빠지거나 `expiresAt` 이 이미 지났으면 Spring 은 저장하지 않고 503 `INTEGRATION_MALL_UNAVAILABLE` 로 끝냅니다.

## 쇼핑몰 화면

| 화면 | 주소 | 비고 |
|---|---|---|
| 허락 | `/connect/authorize?client_id&redirect_uri&state&return_url` | 로그인 안 했으면 로그인부터. 요청 값이 틀리면 돌려보내지 않고 "연결 요청을 확인할 수 없어요" |
| 토큰 로그인 | `/connect/session#token=…` | 실행기 고정 코드가 연다. 토큰은 `#` 뒤에 둬서 서버 기록에 남지 않는다. 성공하면 `/main`, 실패하면 제목 **"연결이 만료됐어요"** → 실행기는 `NEEDS_AUTH` · `SESSION_EXPIRED` 로 보고한다 |

- AI 워커는 이 화면들을 열 수 없습니다 ([브라우저 도구 계약](../browser-tools/README.md#갈-수-있는-화면)).

## 실행기 API (Spring 이 제공)

`GET /executor/commands/{commandId}/mall-session`, 헤더 `X-Command-Token`

| 상태 | 본문 | 실행기가 할 일 |
|---|---|---|
| 200 | `executor.mall-session.response.json` | 명령 확인 칸(`commandStoreId` · `commandType` · `commandExpiresAt`)을 받은 명령 본문과 대조한 뒤 `accessToken` 으로 `/connect/session#token=…` 을 연다 ([실행기 계약 주고받기](../executor/README.md#주고받기)) |
| 409 `COMMAND_FINISHED` | `{ code, message }` | Spring 이 이미 결과를 받은 명령. 아무것도 하지 않는다 (#408) |
| 401 | `executor.invalid-command-token.json` | 토큰이 없거나 틀리거나 만료 · 폐기 · 다른 명령의 토큰. 명령을 처리하지 않는다 |
| 409 `MALL_AUTH_REQUIRED` | `executor.mall-session.auth-required.json` | 연결한 적 없음 · 끊음 → `NEEDS_AUTH` · `AUTH_REQUIRED` |
| 409 `MALL_SESSION_EXPIRED` | `executor.mall-session.session-expired.json` | 토큰 만료 · 사라짐 → `NEEDS_AUTH` · `SESSION_EXPIRED` |

- 매장 · 쇼핑몰은 경로가 아니라 **명령 전용 토큰이 정합니다.** 다른 매장 · 쇼핑몰의 연결 토큰은 받을 수 없습니다.
- 명령 만료 전에는 여러 번 불러도 됩니다 (로그인을 다시 해야 할 때).
- 명령 전용 토큰은 Spring 이 명령마다 발급합니다(`PurchaseCommandTokenService.issue`). 쇼핑몰 로그인이 필요한 명령(`LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` · `LIST_ORDERS` · `CREATE_CHECKOUT`)에만 발급하고, 그 밖의 종류가 담긴 토큰은 401 입니다. 실행기 · AI 워커에 전달하는 방법은 발주 실행(#408) 계약에서 정합니다.
- 받은 연결 토큰은 명령 결과 · 로그 · AI 워커에 넘기지 않습니다. 명령이 끝나면 버립니다 (명령 전용 토큰을 폐기해도 이미 받은 연결 토큰은 만료 전까지 쇼핑몰에서 유효합니다. 명령 단위로 짧게 쓰는 세션 토큰은 아직 없습니다).
- `/executor/**` 는 사용자 JWT · 내부 토큰(`X-Internal-Token`)으로 들어올 수 없습니다. 바깥(ALB)에서 막을지는 실행기 배치(#467)에서 정합니다.

## 한계

- 같은 code 를 5분 안에 다시 쓰는 것, 쇼핑몰이 연결 토큰을 취소하는 것은 막지 못합니다. 연결 끊기는 Spring 이 Redis 값을 지워 더는 넘기지 않는 것으로 합니다.
