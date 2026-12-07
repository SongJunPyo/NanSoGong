# 주문서 만들기 AI 작업 계약 (#408 · #40)

사장님이 [주문서 만들기]를 누르면 Spring 이 실행기에 `CREATE_CHECKOUT` 을 보내고, 실행기가 받으면(`202`) Spring 이 이 AI 작업을 시작합니다. 작업은 명령 전용 토큰으로 실행기 브라우저를 조작해 주문서까지 갑니다 ([브라우저 도구 계약](../browser-tools/README.md)). 결제는 하지 않습니다.

이 폴더는 **Spring ↔ AI 워커** 사이 모양을 정합니다. 실행기가 받는 명령 · 보내는 결과는 [실행기 계약](../executor/README.md)입니다.

| 파일 | 내용 | 읽는 테스트 |
|---|---|---|
| `job.params.json` | 작업 입력 (`POST /jobs` 의 `input`) = `ai_job.request_params` | `PurchaseCheckoutFlowTest` (Spring), #40 (Python) |
| `token.response.json` | `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` 200 | 같은 테스트 |

## 작업

- 종류 `PURCHASE_EXECUTE`, 업무 키 `purchase-checkout:{commandId}`, `execution_id` = 주문서 실행. 매장에 진행 중인 주문서 작업은 하나다 (실행기도 한 번에 명령 하나).
- 입력은 `{ commandId }` 뿐입니다. 명령 본문 · 토큰은 아래 API 로 받습니다.
- 기한은 15분입니다. 기한이 지나면 다른 작업처럼 `FAILED` · `TIMED_OUT` 으로 닫힙니다 (실행기 · AI 는 결제하지 않아 주문이 나갔을 수 있는 경우가 없다).
- **주문서 결과는 실행기 보고가 기준입니다.** 워커의 작업 보고(`POST /internal/ai-jobs/{jobId}/reports`)는 진행 표시용이고, Spring 은 발주 상태에 쓰지 않습니다. 실행기 결과가 오면 Spring 이 작업을 먼저 닫을 수 있고, 그 뒤 워커 보고는 무시됩니다.

## 토큰 받기

`GET /internal/ai-jobs/{jobId}/commands/{commandId}/token`, 헤더 `X-Internal-Token`

| 상태 | 본문 | 뜻 |
|---|---|---|
| 200 | `token.response.json` | `commandToken` 으로 실행기 `POST /commands/{commandId}/browser` 를 부른다. `command` 는 실행기에 보낸 명령 그대로 (담을 상품 · 옵션 이름 · 수량) |
| 404 | `{ code, message }` | 진행 중인 주문서 작업이 아니거나 이 작업의 명령이 아니다 |
| 409 `COMMAND_FINISHED` | `{ code, message }` | 실행기 결과를 이미 받았거나 토큰을 쓸 수 있는 시간(명령 `expiresAt` + 10분)이 지났다. 조작을 멈춘다 |

- 실행기가 명령과 함께 받은 토큰과 **같은 값**입니다. 실행기는 그 토큰으로만 브라우저 도구를 열어 줍니다. Spring 은 토큰 원문을 Redis 에 암호문으로만 둡니다 (DB · 로그에는 두지 않는다).
- 워커는 토큰을 메모리에만 둡니다. 체크포인트 · 그래프 상태 · 로그 · LangSmith 추적에 넣지 않습니다.
