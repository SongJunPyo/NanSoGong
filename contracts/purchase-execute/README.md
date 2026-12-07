# 주문서 만들기 AI 작업 계약 (#408 · #40)

사장님이 [주문서 만들기]를 누르면 Spring 이 실행기에 `CREATE_CHECKOUT` 을 보내고, 실행기가 받으면(`202`) Spring 이 이 AI 작업(`PURCHASE_EXECUTE`)을 시작합니다. 워커는 명령 전용 토큰으로 실행기 브라우저를 조작해 주문서까지 갑니다 ([브라우저 도구 계약](../browser-tools/README.md)). 결제는 하지 않습니다. 주문서와 승인 범위의 대조 · 결과 보고는 실행기가 합니다.

이 폴더는 **Spring ↔ AI 워커** 사이 모양을 정합니다. 실행기가 받는 명령 · 보내는 결과는 [실행기 계약](../executor/README.md)입니다. 모양이 바뀌면 이 파일을 먼저 고칩니다.

| 파일 | 내용 | 읽는 테스트 |
|---|---|---|
| `job.params.json` | 작업 입력 (`POST /jobs` 의 `input`) = `ai_job.request_params` | `PurchaseCheckoutFlowTest` (Spring), `ai/tests/test_purchase_execute_contracts.py` (Python) |
| `token.response.json` | `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` 200 | 같은 테스트 |

## 작업

- 종류 `PURCHASE_EXECUTE`, 업무 키 `purchase-checkout:{commandId}`, `execution_id` = 주문서 실행. 매장에 진행 중인 주문서 작업은 하나다 (실행기도 한 번에 명령 하나).
- 입력은 `{ commandId }` 뿐입니다. 명령 본문 · 토큰은 아래 API 로 받습니다. 작업 입력은 작업 저장소에 남기 때문입니다.
- 기한은 15분입니다. 기한이 지나면 다른 작업처럼 `FAILED` · `TIMED_OUT` 으로 닫힙니다 (실행기 · AI 는 결제하지 않아 주문이 나갔을 수 있는 경우가 없다).
- **주문서 결과는 실행기 보고가 기준입니다.** 워커의 작업 보고(`POST /internal/ai-jobs/{jobId}/reports`)는 진행 표시용이고, Spring 은 발주 상태에 쓰지 않습니다. 실행기 결과가 오면 Spring 이 작업을 먼저 닫을 수 있고, 그 뒤 워커 보고는 무시됩니다.

## 토큰 받기

`GET /internal/ai-jobs/{jobId}/commands/{commandId}/token`, 헤더 `X-Internal-Token`

| 상태 | 본문 | 뜻 |
|---|---|---|
| 200 | `token.response.json` | `commandToken` 으로 실행기 `POST /commands/{commandId}/browser` 를 부른다. `command` 는 실행기에 보낸 명령 그대로 ([`../executor/command.create-checkout.json`](../executor/command.create-checkout.json): 담을 상품 · 옵션 이름 · 수량 · 판매자) |
| 404 | `{ code, message }` | 진행 중인 주문서 작업이 아니거나 이 작업 · 매장의 명령이 아니다 |
| 409 `COMMAND_FINISHED` | `{ code, message }` | 실행기 결과를 이미 받았거나 토큰을 쓸 수 있는 시간(명령 `expiresAt` + 10분)이 지났다. 조작을 멈춘다 |

- `expiresAt` 은 토큰 만료입니다 (= 명령 `expiresAt` + 10분).
- 실행기가 명령과 함께 받은 토큰과 **같은 값**입니다. 실행기는 그 토큰으로만 브라우저 도구를 열어 줍니다. Spring 은 토큰 원문을 암호화해 Redis 에 `commandId` 별로 두고, 토큰과 같은 TTL 로 지웁니다 (DB · 로그에는 두지 않는다).
- 워커는 `command` 가 `CREATE_CHECKOUT` 이 아니거나 `commandId` 가 요청과 다르면 받지 않습니다 (`SPRING_REJECTED`).
- 워커는 토큰을 메모리에만 둡니다. 명령 본문도 그래프 상태에 넣지 않습니다. 체크포인트 · 그래프 상태 · 작업 보고 · 로그 · LangSmith 추적에 토큰이 남지 않습니다 ([AI 규칙 인증 · 입력 데이터](../../docs/rules/ai.md#인증--입력-데이터)).

## 작업 결과

| 상태 | `errorCode` | 뜻 |
|---|---|---|
| `SUCCEEDED` | — | 주문서 화면에 도착해 실행기가 명령을 끝냈다 |
| `FAILED` | `STEP_LIMIT` · `PAGE_ERROR` | 행동 횟수 · 시간 상한, 쇼핑몰 화면을 연달아 열지 못함 (또는 보여 주면 안 되는 화면을 받음) |
| `FAILED` | `COMMAND_ENDED` | 실행기가 먼저 명령을 끝냄 (만료 · 로그인 실패) 또는 토큰을 받지 않음 |
| `FAILED` | `BROWSER_ERROR` | 조작 중 실행기 연결 · 모델 호출 오류 |
| `FAILED` | `GENERATION_FAILED` | 모델이 연달아 형식에 맞는 행동을 주지 못함 |
| `FAILED` | `EXECUTOR_NOT_CONFIGURED` | 워커에 실행기 주소(`EXECUTOR_BASE_URL`)가 없음 |
| `FAILED` | `SPRING_REJECTED` | 토큰 API 가 `404` · `409`, 또는 응답 모양이 틀리거나 명령이 맞지 않음 |
| `FAILED` | `TIMED_OUT` | (Spring 이 닫음) 시작 뒤 15분이 지남 |

- 작업 결과는 기록용입니다. 주문서 · 발주 · 실행 상태는 Spring 이 **실행기 결과 보고**로만 바꿉니다. 예: 마지막 [주문하기] 응답이 끊기면 주문서가 만들어졌어도 작업은 `BROWSER_ERROR` 일 수 있다.
- **조작을 시작한 뒤에는 다시 시도하지 않습니다.** 다시 하면 첫 상품부터 또 담아 사장님 장바구니에 같은 상품이 두 번 남습니다 (실행기는 주문서를 `SCOPE_MISMATCH` 로 막지만 장바구니는 그대로다). 토큰 받기의 일시 오류만 다시 시도합니다 (최대 3번).
- 조작이 5분을 넘길 수 있어 이 작업은 워커 임대 기한을 15분으로 잡습니다 (`app/jobs/handlers.py` `PurchaseExecuteHandler.lease`). Spring 도 15분이 지나면 `TIMED_OUT` 으로 닫습니다. 그래서 조작 중 워커가 죽어 다른 워커가 이어받으면 토큰 API 가 `404` 를 주고, 조작이 처음부터 다시 돌지 않습니다.
