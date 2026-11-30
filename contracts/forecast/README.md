# 수요예측 API 계약 예시 (#37)

Spring 예측 스케줄러 → Python `POST /forecast` 가 주고받는 JSON 예시입니다. 실행 방식은 [AI 규칙 수요 예측](../../docs/rules/ai.md#수요-예측)에 있습니다.
Python(`ai/tests/test_forecast_models.py`)이 이 파일로 모양을 검증합니다. Spring 쪽 계약 테스트는 예측 스케줄러를 만들 때 같은 파일을 읽게 합니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고칩니다.

| 파일 | 내용 | Python 타입 |
|---|---|---|
| `forecast.request.json` | 요청 (Spring 이 보내는 모양) | `ForecastRequest` |
| `forecast.response.json` | 응답 (Python 이 실제로 내보내는 모양) | `ForecastResponse` |

## 요청

- 입력은 **메뉴별 일별 판매량**입니다 (원본 주문이 아닙니다). 메뉴는 기본 메뉴만 보냅니다.
- `qty` = 그 영업일(`business_date`)의 판매 수량 − 취소 수량. 정수, 0 이상 99,999,999 이하 (예측 수량을 저장하는 `DECIMAL(10,2)` 의 정수부 8자리). 넘으면 400 `INVALID_REQUEST`.
- **`qty: 0` 은 실제로 안 팔린 날, `qty: null` 은 판매 기록을 받지 못한 날**입니다. Python 은 `null` 을 0 으로 바꾸지 않습니다.
  - 가정: 메뉴 출시 전 날도 지금은 `null` 로 보냅니다 (어느 쪽이든 예측에 쓸 기록이 없다). 모델이 둘을 구분해야 하면 칸을 추가합니다.
- `dailySales` 는 `historyFrom` ~ `historyTo` 의 **모든 날을 한 번씩** 담습니다 (순서는 상관없음). 빠지거나 겹치면 400.
- 분석 기간 길이는 계약에 고정하지 않습니다. 예측기(모델)가 필요한 길이를 정하고, Spring 은 설정값으로 보냅니다. 최대 1096일.
- 예측 기간은 `historyTo` 다음 날 이후, 최대 14일입니다.
- `dataAsOf` 는 판매 데이터 기준 시각(오프셋 포함 ISO 8601)이고, 응답에 그대로 돌아옵니다.
- `storeId` 는 모델 피처로 쓰일 수 있습니다 (전 매장을 모델 하나로 학습). 로그 · 추적에도 씁니다.
- 날씨 · 특일은 보내지 않습니다. 모델도 피처로 쓰지 않습니다 (#34 ①). 모델이 판매 말고 다른 입력을 쓰게 되면 칸을 추가하고 이 문서를 고칩니다.

## 응답

- `menus` 는 요청의 `menus` 와 같은 순서 · 같은 개수입니다.
- `status`
  - `OK`: `forecasts` 에 예측 기간의 모든 날이 있습니다.
  - `INSUFFICIENT_DATA`: 판매 기록이 부족해 예측하지 않았습니다. `forecasts` 는 빈 목록입니다. **0 으로 채우지 않습니다.** Spring 은 저장하지 않고 마지막 예측을 유지합니다.
- 수량(`predictedQty` · `lowerQty` · `upperQty`)은 0 이상, 소수 2자리까지입니다 (`demand_forecast` 의 `DECIMAL(10,2)`). Python 은 문자열(`"39.50"`)로 보냅니다.
  - `lowerQty` · `upperQty` 는 없으면 `null` 입니다. 있으면 `lowerQty ≤ predictedQty ≤ upperQty`.
  - 하한 · 상한의 뜻은 예측기마다 다릅니다. `placeholder-ma` 는 같은 요일 판매량의 최솟값 · 최댓값, 학습 모델은 분위수(예: 10% · 90%)입니다. 화면 · 재고 설정에서 쓸 때는 `modelVersion` 을 함께 봅니다.
- `drivers` 는 화면 근거 표시용(`demand_forecast.drivers`)이고, 판매 기반 요인만 담습니다. 키는 예측기마다 다릅니다 (예시는 임시 이동평균의 키).
- `modelVersion` 은 30자 이내입니다 (`demand_forecast.model_version`). 임시 예측기는 `placeholder-ma`.
- 예측 자체가 실패하면 수요 0 이 아니라 오류 응답(`{ code, message }`)을 돌려줍니다.

## 호출 · 오류

- `POST /forecast`, 헤더 `X-Internal-Token` 필요. 바로 계산해서 돌려줍니다 (작업 API `/jobs` 와 달리 접수 · 보고 단계가 없습니다).
- 오류가 나면 Spring 은 저장하지 않고 마지막 예측을 유지합니다.

| 상태 | `code` | 언제 |
|---|---|---|
| 400 | `INVALID_REQUEST` | 칸이 빠졌거나, 기간 순서가 틀렸거나, `dailySales` 에 빠진 날 · 겹친 날이 있거나, `qty` 가 0 ~ 99,999,999 정수가 아님 |
| 400 | `HISTORY_TOO_SHORT` | 분석 기간이 예측기가 필요한 일수보다 짧음 (`placeholder-ma` 는 14일) |
| 401 | `INVALID_INTERNAL_TOKEN` | 내부 토큰이 없거나 틀림 |
| 500 | `FORECAST_FAILED` | 예측기가 실패했거나, 예측기 결과가 이 계약에 맞지 않음 |
| 503 | `FORECAST_NOT_READY` | 서버가 뜰 때 예측기(모델)를 불러오지 못함 |
| 500 | `INTERNAL_ERROR` | 그 밖의 서버 오류 |
