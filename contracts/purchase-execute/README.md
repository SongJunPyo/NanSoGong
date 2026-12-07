# 주문서 만들기 AI 작업 계약 예시 (#40 · #408)

Spring 이 실행기에 `CREATE_CHECKOUT` 을 보내고 실행기가 받으면(`202`), Spring 은 AI 작업(`PURCHASE_EXECUTE`)을 시작합니다. AI 워커는 명령 전용 토큰을 받아 실행기 브라우저를 조작해 주문서까지 갑니다 ([브라우저 도구 계약](../browser-tools/README.md)). 주문서와 승인 범위의 대조 · 결과 보고는 실행기가 합니다 ([실행기 계약](../executor/README.md)). 이 폴더는 Spring ↔ AI 워커 사이 모양만 정합니다.

Python(`ai/tests/test_purchase_execute_contracts.py`)이 이 파일들로 모양을 검증합니다. 모양이 바뀌면 이 파일을 먼저 고칩니다.

🚨 가정: 아래 모양은 #408 에 제안한 것이고 Spring 쪽 답을 받기 전입니다. 답이 다르면 이 파일부터 고칩니다.
규칙 문서(`docs/rules/architecture.md` · `domain.md` · `ai.md`)의 "토큰은 해시만 저장 · 명령 만료와 함께 만료 · `PURCHASE_EXECUTE` 는 시작하지 않음"은 #408 결정 전 내용이고, Spring PR(#408)에서 함께 고칩니다.

| 파일 | API | 비고 |
|---|---|---|
| `job.input.json` | `POST /jobs` 의 `input` (`jobType: PURCHASE_EXECUTE`) | `{ command }` = 실행기에 보낸 `CREATE_CHECKOUT` 명령 그대로 ([`../executor/command.create-checkout.json`](../executor/command.create-checkout.json)) |
| `command-token.response.json` | `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` 응답 | 명령 전용 토큰 원문 |

## 작업 입력

- `command` 는 실행기에 보낸 명령과 같습니다. 워커는 여기서 담을 상품 · 옵션 이름 · 수량 · 판매자를 읽어 조작 목표를 만듭니다.
- 토큰은 넣지 않습니다. 작업 입력은 작업 저장소에 남기 때문입니다. 명령 본문에는 비밀값이 없습니다 ([실행기 계약 공통](../executor/README.md#공통): 배송지 · 로그인 세션 등은 명령에 넣지 않는다).
- `CREATE_CHECKOUT` 이 아닌 명령이면 접수 400 `INVALID_JOB_INPUT` 입니다.

## 토큰 받기

`GET /internal/ai-jobs/{jobId}/commands/{commandId}/token` (`X-Internal-Token`)

| 상태 | 뜻 | 워커 |
|---|---|---|
| `200` | `{ commandId, commandToken, expiresAt }`. `expiresAt` 은 토큰 만료 (= 명령 `expiresAt` + 10분) | 토큰으로 실행기 브라우저 도구를 부른다 |
| `404` | 그 작업 · 매장의 명령이 아님 | 작업 `FAILED` (`SPRING_REJECTED`) |
| `409 COMMAND_FINISHED` | 실행기가 이미 결과를 보고한 명령 | 작업 `FAILED` (`SPRING_REJECTED`) |

- 토큰은 워커 메모리에만 둡니다. 체크포인트 · 그래프 상태 · 작업 보고 · LangSmith 추적 · 로그에 넣지 않습니다 ([AI 규칙 인증 · 입력 데이터](../../docs/rules/ai.md#인증--입력-데이터)).
- Spring 은 토큰 원문을 암호화해 Redis 에 `commandId` 별로 두고, 토큰과 같은 TTL 로 지웁니다 (#408).
