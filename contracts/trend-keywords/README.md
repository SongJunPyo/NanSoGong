# 카페 트렌드 키워드 API 계약 예시

Spring → Python `POST /trend-keywords` 가 주고받는 JSON 예시입니다. 신메뉴 추천 화면에 버튼으로 보여 줄 요즘 이슈 키워드입니다. 실행 방식은 [AI 규칙 트렌드 키워드](../../docs/rules/ai.md#트렌드-키워드)에 있습니다.
Python(`ai/tests/test_trend_routes.py`)과 Spring(`AgentTrendKeywordFlowTest`)이 이 파일로 모양을 검증합니다. Spring 의 보관 · 조회 규칙은 [도메인 규칙 카페 트렌드 키워드](../../docs/rules/domain.md#카페-트렌드-키워드)에 있습니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고칩니다.

| 파일 | 내용 | Python 타입 |
|---|---|---|
| `request.json` | 요청 (Spring 이 보내는 모양) | `TrendKeywordsRequest` |
| `response.json` | 응답 (Python 이 실제로 내보내는 모양) | `TrendKeywords` |

## 요청

- `baseDate`: 한국 날짜. 최근 2주 = `baseDate` 까지 14일입니다.
- `X-Internal-Token` 헤더가 필요합니다.

## 응답

- `keywords` 는 1 ~ 4개입니다. 0개면 200 이 아니라 502 입니다.
- `keyword`: 실제 글에 나온 짧은 메뉴 · 재료 · 맛 표현 (20자 이하). 관련 줄임말 · 유행어도 가능하며 브랜드 이름은 제외합니다.
- `reason`: 왜 요즘 이슈인지 한 문장 (AI 가 쓴 글).
- `sources`: 근거 글 1 ~ 3개. `url` 은 이번 웹 검색 결과에 실제로 있던 주소만 남습니다 (Python 이 확인). Python 은 AI 가 적은 `date` 가 `YYYY-MM-DD` 형식이고 `baseDate` 까지 최근 2주 안인 출처만 남깁니다. 날짜가 `null` 이거나 읽을 수 없으면 그 출처를 뺍니다. 응답의 `date` 칸은 글자이며, Spring 은 이미 보관한 예전 결과의 `null` · 다른 날짜 형식을 그대로 보여 줍니다.
- `model`: 실제로 답한 모델. 안전 분류로 거절되면 서버가 다른 모델로 다시 답하므로 요청한 모델과 다를 수 있습니다.

## 오류

본문은 `{ "code", "message" }` 입니다.

| 상태 | `code` | 언제 | Spring 이 할 일 |
|---|---|---|---|
| 400 | `INVALID_REQUEST` | `baseDate` 가 없거나 날짜가 아님 | 요청을 고친다 |
| 401 | `INVALID_INTERNAL_TOKEN` | 내부 토큰이 없거나 틀림 | 설정을 확인한다 |
| 502 | `TREND_KEYWORDS_FAILED` | 출처가 확인된 키워드 0개, 답 형식 오류, 거절, Claude 연결 실패 · 시간 초과 | 다음에 다시 부른다 |
| 503 | `TREND_NOT_READY` | AI 서비스에 Claude 키가 없음 | 다음에 다시 부른다 |

## 부르는 방식 (Spring)

- 응답까지 몇 분 걸릴 수 있습니다. Python 은 Claude 호출 하나를 3분까지 기다리고(자동 재시도 없음), 검색이 길어져 멈추면 3번까지 이어 받습니다. 최악 약 9분이라 **Spring 은 응답을 10분까지 기다립니다.**
- 전국 공통 결과라 매장마다 부르지 않습니다. 결과를 보관해 두고 모든 매장 화면이 같이 씁니다.
- 2주에 한 번 새로 만듭니다. 정기 작업이 매일 보관된 결과의 `baseDate` 를 보고, 결과가 없거나 오늘보다 14일 이상 지났을 때만 부릅니다 (실패하면 다음 정기 작업이 다시 부른다). 보관 기간은 30일로 넉넉히 두어 새 결과를 받기 전까지 이전 결과가 남습니다.
- 서버가 여러 대여도 한 대만 부르게 합니다 (부를 때마다 요금).
- 한 번 부르는 비용: 토큰 요금 + 웹 검색 최대 8회 (1회 0.01달러).
