# 주문서 만들기 AI 작업 계약 예시 (#40 · #408)

Spring 이 실행기에 `CREATE_CHECKOUT` 을 보내고 실행기가 받으면(`202`), Spring 은 AI 작업(`PURCHASE_EXECUTE`)을 시작합니다. AI 워커는 명령 전용 토큰을 받아 실행기 브라우저를 조작해 주문서까지 갑니다 ([브라우저 도구 계약](../browser-tools/README.md)). 주문서와 승인 범위의 대조 · 결과 보고는 실행기가 합니다 ([실행기 계약](../executor/README.md)). 이 폴더는 Spring ↔ AI 워커 사이 모양만 정합니다.

Python(`ai/tests/test_purchase_execute_contracts.py`)이 이 파일들로 모양을 검증합니다. 모양이 바뀌면 이 파일을 먼저 고칩니다.

모양은 #408 에서 정했습니다 (PR #546 리뷰). Spring PR(#408)도 이 폴더에 같은 이름의 파일을 둡니다. README 는 그 PR 이 머지된 뒤 합칩니다.
규칙 문서(`docs/rules/architecture.md` · `domain.md` · `ai.md`)의 "토큰은 해시만 저장 · 명령 만료와 함께 만료 · `PURCHASE_EXECUTE` 는 시작하지 않음"은 #408 결정 전 내용이고, Spring PR(#408)에서 함께 고칩니다.

| 파일 | API | 비고 |
|---|---|---|
| `job.params.json` | `POST /jobs` 의 `input` (`jobType: PURCHASE_EXECUTE`) | `{ commandId }` 만. 명령 본문 · 토큰은 넣지 않는다 |
| `token.response.json` | `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` 응답 | 명령 전용 토큰 원문 + 그 명령(`command`) |

## 작업 입력

- `commandId` 는 실행기에 보낸 `CREATE_CHECKOUT` 명령의 번호입니다. 워커는 이 번호로 토큰과 명령을 받습니다.
- 토큰 · 명령 본문은 넣지 않습니다. 작업 입력은 작업 저장소에 남기 때문입니다.

## 토큰 받기

`GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` (`X-Internal-Token`)

| 상태 | 뜻 | 워커 |
|---|---|---|
| `200` | `{ commandId, commandToken, expiresAt, command }` | `command` 로 조작 목표를 만들고, 토큰으로 실행기 브라우저 도구를 부른다 |
| `404` | 그 작업 · 매장의 명령이 아님, 또는 작업이 이미 닫힘 | 작업 `FAILED` (`SPRING_REJECTED`) |
| `409 COMMAND_FINISHED` | 실행기가 이미 결과를 보고한 명령 | 작업 `FAILED` (`SPRING_REJECTED`) |

- `expiresAt` 은 토큰 만료입니다 (= 명령 `expiresAt` + 10분).
- `command` 는 실행기에 보낸 명령 그대로입니다 ([`../executor/command.create-checkout.json`](../executor/command.create-checkout.json)). 워커는 여기서 담을 상품 · 옵션 이름 · 수량 · 판매자를 읽습니다. `CREATE_CHECKOUT` 이 아니거나 `commandId` 가 요청과 다르면 받지 않습니다 (`SPRING_REJECTED`).
- 토큰은 워커 메모리에만 둡니다. 명령 본문도 그래프 상태에 넣지 않습니다. 체크포인트 · 그래프 상태 · 작업 보고 · LangSmith 추적 · 로그에 토큰이 남지 않습니다 ([AI 규칙 인증 · 입력 데이터](../../docs/rules/ai.md#인증--입력-데이터)).
- Spring 은 토큰 원문을 암호화해 Redis 에 `commandId` 별로 두고, 토큰과 같은 TTL 로 지웁니다 (#408).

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
| `FAILED` | `TIMED_OUT` | (Spring 이 닫음, #408 Spring PR) 시작 뒤 15분이 지남 |

- 작업 결과는 기록용입니다. 주문서 · 발주 · 실행 상태는 Spring 이 **실행기 결과 보고**로만 바꿉니다 (실행기 결과가 더 정확하다: 주문서 대조는 실행기가 한다). 예: 마지막 [주문하기] 응답이 끊기면 주문서가 만들어졌어도 작업은 `BROWSER_ERROR` 일 수 있다.
- **조작을 시작한 뒤에는 다시 시도하지 않습니다.** 다시 하면 첫 상품부터 또 담아 사장님 장바구니에 같은 상품이 두 번 남습니다 (실행기는 주문서를 `SCOPE_MISMATCH` 로 막지만 장바구니는 그대로다). 토큰 받기의 일시 오류만 다시 시도합니다 (최대 3번).
- 조작이 5분을 넘길 수 있어 이 작업은 워커 임대 기한을 15분으로 잡습니다 (`app/jobs/handlers.py` `PurchaseExecuteHandler.lease`). Spring 은 이 작업도 15분이 지나면 `TIMED_OUT` 으로 닫습니다 (결제하지 않으므로). 그래서 조작 중 워커가 죽어 다른 워커가 이어받으면 토큰 API 가 `404` 를 주고, 조작이 처음부터 다시 돌지 않습니다.
