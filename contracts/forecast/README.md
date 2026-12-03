# 수요예측 API 계약 예시 (#37)

Spring 예측 스케줄러 → Python `POST /forecast` 가 주고받는 JSON 예시입니다. 실행 방식은 [AI 규칙 수요 예측](../../docs/rules/ai.md#수요-예측)에 있습니다.
Python(`ai/tests/test_forecast_models.py`)과 Spring(`backend/.../contract/ForecastContractTest.java`)이 이 파일로 모양을 검증합니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고칩니다.

| 파일 | 내용 | Python 타입 | Java 타입 |
|---|---|---|---|
| `forecast.request.json` | 요청 (Spring 이 보내는 모양) | `ForecastRequest` | `AgentForecastClient.ForecastRequest` |
| `forecast.response.json` | 응답 (Python 이 실제로 내보내는 모양) | `ForecastResponse` | `AgentForecastService.ForecastResponse` |

## 요청

- 입력은 **메뉴별 일별 판매량 + 메뉴 분류 + 날짜별 휴무 · 매장 일정**입니다 (원본 주문이 아닙니다, #201). 메뉴는 기본 메뉴만 보냅니다.
- 요일 · 주말 · 월 · 공휴일은 보내지 않습니다. Python 이 날짜로 만듭니다 (공휴일은 학습과 같은 `holidays` 라이브러리, 대체공휴일 포함).
- 날씨는 보내지 않습니다. 모델 입력이 아닙니다.
- `qty` = 그 영업일(`business_date`)의 판매 수량 − 취소 수량. 정수, 0 이상 99,999,999 이하 (예측 수량을 저장하는 `DECIMAL(10,2)` 의 정수부 8자리). 넘으면 400 `INVALID_REQUEST`.
- **`qty` 는 지금의 POS 메뉴 연결 기준으로 셉니다.** 판매 항목에 저장된 `menu_id` 는 저장할 때 연결된 경우에만 채워지고 나중에 바뀌지 않기 때문입니다. Spring 은 판매 항목의 POS 메뉴 코드를, 그 판매를 받은 연동의 **지금 기본 메뉴 연결**로 다시 찾아 메뉴를 정합니다.
  - 기본 메뉴 연결 = 옵션 코드가 빈 값(`pos_option_code = ''`)이고 상태가 `MAPPED` 인 연결, 그리고 연결된 메뉴가 기본 메뉴(옵션 메뉴가 아님)인 것. 옵션 연결은 세지 않습니다 (같은 POS 메뉴 코드에 옵션 연결이 여럿 있어 두 번 세게 된다).
  - 연결 표(`pos_menu_mapping`)는 메뉴 도메인 것이라 직접 읽지 않고, 메뉴 도메인의 `MenuService.resolveBaseMenus` 로 조회합니다 (#99, [도메인 사이 메서드 계약](../../docs/rules/domain.md#도메인-사이-메서드-계약)).
  - 지금도 연결되지 않은 코드 · '제외'로 정한 코드의 판매는 어느 메뉴에도 넣지 않습니다.
  - 연결을 나중에 하면, 그다음 예측부터 연결 전에 팔린 판매도 그 메뉴에 들어갑니다.
- **`qty: 0` 은 실제로 안 팔린 날, `qty: null` 은 판매 기록이 없어 셀 수 없는 날**입니다. Python 은 `null` 을 0 으로 바꾸지 않습니다. Spring 은 아래 날을 `null` 로 보냅니다.

  | `null` 로 보내는 날 | 이유 |
  |---|---|
  | 그 매장이 POS 판매 수집을 시작하기 전 | 판매가 있었는지 알 수 없다 |
  | 그 메뉴의 첫 판매일(지금 연결 기준) 전 | 출시 전이라 예측에 쓸 기록이 없다 |

  - 두 이유를 한 `null` 로 합칩니다. 모델이 "출시 전"과 "기록 없음"을 구분해야 하면 칸을 추가합니다.
  - 한 매장에 POS 연동이 둘 이상일 때 수집 시작 기준은 **미정**입니다 ([아키텍처 미정 사항](../../docs/rules/architecture.md#미정-사항)). 지금 Spring 은 매출 조회의 받은 범위와 같이 매장 전체의 첫 판매일을 씁니다 (가정). 완료일 조회 계약은 `IntegrationService.salesCompleteThrough`로 제공하며, 여러 POS의 집계 기준은 [판매 수집 완료일](../../docs/rules/domain.md#판매-수집-완료일)을 따릅니다.
- **`historyTo` 는 `completeThrough`(판매를 다 받은 마지막 날, 연동의 `sync_state`) 이하**입니다. 다 받지 못한 날을 분석 기간에 넣으면 늦게 들어올 판매가 0 으로 굳기 때문입니다.
  - 그래서 `historyTo` 와 `targetFrom` 사이에 빈 날이 생길 수 있습니다 (예: 어제 판매를 다 받지 못했으면 `historyTo` = 그저께, `targetFrom` = 오늘). Python 은 빈 날을 허용합니다.
  - 빈 날만큼 예측 기간이 짧아집니다 (예측 끝 날짜는 `historyTo` + 14일 이내, 아래). 판매 수집이 14일 넘게 멈추면 예측할 날이 없습니다.
  - **Spring 예측 입력은 `historyTo = min(POS 마지막 동기화 날짜(한국)의 전날, completeThrough)` 를 씁니다.** 동기화한 당일은 판매가 덜 들어왔을 수 있어 넣지 않습니다. 완료일은 `IntegrationService.salesCompleteThrough` 로 읽고, 완료일을 모르는 매장은 예측하지 않습니다 (#296).
  - 실제 POS 판매 수집기는 아직 완료일을 기록하지 않습니다 (데모 데이터만 채움). 그래서 지금은 완료일이 들어 있는 매장만 예측합니다.
- `dailySales` 는 `historyFrom` ~ `historyTo` 의 **모든 날을 한 번씩** 담습니다 (순서는 상관없음). 빠지거나 겹치면 400.
- **분석 기간은 28일**(`historyTo` 포함 28일)입니다. 모델의 과거 판매 피처가 가장 멀리 보는 날이 데이터 마지막 날의 27일 전입니다. Python 이 받는 최소 길이는 예측기가 정하고(`lgbm-v2` 28일, 임시 예측기 `placeholder-ma` 14일), 최대는 1096일입니다.
- 예측 기간은 `historyTo` 다음 날 이후이고, **예측 끝 날짜(`targetTo`)는 `historyTo` + 14일 이내**입니다. 모델이 데이터 마지막 날 다음 14일만 예측하기 때문입니다. 빈 날이 생기면 그만큼 예측 기간이 짧아집니다. 넘으면 400.
- `menus[].category` 는 `menu.category` 입니다 (분류 피처). 비어 있으면 `null` 이고, 칸은 꼭 보냅니다.
- `calendar` 는 `historyFrom` ~ `targetTo` 의 **모든 날을 한 번씩** 담습니다 (빈 날 포함, 순서는 상관없음). 빠지거나 겹치면 400.
  - `closed`: 정기 휴무(`store.closed_days`) 또는 임시휴무(`TEMP_CLOSURE`) 일정이 있는 날. 분석 기간에서는 그날 판매를 평균에서 빼고, 예측 기간에서는 모델 없이 0 으로 예측합니다.
  - `schedules`: 그날 걸린 매장 일정 `{ scheduleId, type, expectedImpact }`. 숨긴 일정은 보내지 않습니다. 모델은 예측 기간 날의 일정만 씁니다 (`EXAM` · `VACATION` · `LOCAL_EVENT` · `OTHER` 의 `INCREASE` / `DECREASE`). 쓰지 않는 일정(`UNKNOWN` · 빈 `OTHER`)은 보내도 무시합니다. `scheduleId` 는 예측 근거 `drivers.scheduleIds` 에 남습니다.
  - 일정이 걸린 날은 `schedule.start_at` ~ `end_at` 의 한국 시간 날짜입니다. **`end_at` 은 끝을 포함하지 않는 시각**이라(종일 일정은 마지막 날의 다음 날 00:00), Spring 은 `end_at` 이 00:00 이면 그 날을 넣지 않습니다. 예: 12-01 00:00 ~ 12-03 00:00 종일 일정 → 12-01 · 12-02.
  - `TEMP_CLOSURE` 일정이 걸린 날은 `closed: true` 이고, 그 일정도 `schedules` 에 넣습니다 (휴무일 예측의 근거 `scheduleIds`).
  - **지금 Spring 에는 매장 일정(`schedule`) 코드가 없어 `schedules` 는 늘 빈 목록이고, 임시휴무도 `closed` 에 넣지 않습니다.** `closed` 는 정기 휴무 요일만 반영합니다. 일정 코드가 생기면 위 규칙대로 채웁니다.
- `dataAsOf` 는 **Spring 이 이 입력 판매량을 집계한 시각**(오프셋 포함 ISO 8601)이고, 응답에 그대로 돌아옵니다. 실행마다 새 값이라, 메뉴 연결이 바뀌거나 늦게 들어온 판매가 있으면 다음 실행의 예측에 반영됩니다. 저장할 때 예측을 구분하는 값으로 씁니다 ([AI 규칙 수요 예측](../../docs/rules/ai.md#수요-예측)).
- `storeId` · `menuId` 는 모델 피처입니다. 학습에 없던 매장 · 메뉴는 모델 대신 기준값으로 예측합니다 (응답 `drivers.method`). 로그 · 추적에도 씁니다.

## 응답

- `menus` 는 요청의 `menus` 와 같은 순서 · 같은 개수입니다.
- `status`
  - `OK`: `forecasts` 에 예측 기간의 모든 날이 있습니다.
  - `INSUFFICIENT_DATA`: 판매 기록이 부족해 예측하지 않았습니다. 메뉴별로 기록이 있는 날(`qty` 가 `null` 이 아닌 날)이 **14일 미만**이면 이렇게 답합니다 (예측기에 따라 더 엄격할 수 있음). `forecasts` 는 빈 목록입니다. **0 으로 채우지 않습니다.** Spring 은 저장하지 않고 마지막 예측을 유지합니다.
- 수량(`predictedQty` · `lowerQty` · `upperQty`)은 0 이상, 소수 2자리까지입니다 (`demand_forecast` 의 `DECIMAL(10,2)`). Python 은 문자열(`"39.50"`)로 보냅니다.
  - `lowerQty` · `upperQty` 는 없으면 `null` 입니다. 있으면 `lowerQty ≤ predictedQty ≤ upperQty`.
  - 하한 · 상한의 뜻은 예측기마다 다릅니다. `placeholder-ma` 는 같은 요일 판매량의 최솟값 · 최댓값, 학습 모델은 분위수(예: 10% · 90%)입니다. 화면 · 재고 설정에서 쓸 때는 `modelVersion` 을 함께 봅니다.
- `drivers` 는 화면 근거 표시용(`demand_forecast.drivers`)입니다. 날씨는 담지 않습니다.
  - `method` 는 꼭 있습니다: `MODEL`(학습한 모델) · `BASELINE`(기준값 = 같은 요일 최근 평균). 하한 · 상한의 뜻이 방식마다 달라서 줄마다 구분합니다.
  - `BASELINE` 이면 이유 `reason` 을 담을 수 있습니다: `NOT_IN_MODEL`(학습에 없던 매장 · 메뉴). 임시 예측기는 이유 없이 `BASELINE` 입니다.
  - `MODEL` 이면 학습 기준일 `trainedUntil`(학습 데이터의 마지막 날)을 담습니다.
  - 그 밖의 키(`scheduleIds` · 영향 요인 등)는 예측기마다 다릅니다. 예시는 서버가 쓰는 `lgbm-v2` 의 응답이고, 키는 아래와 같습니다.

    | 키 | 언제 | 뜻 |
    |---|---|---|
    | `method` | 모든 줄 | `MODEL` = 모델로 예측 / `BASELINE` = 같은 요일 최근 평균 (학습에 없는 매장 · 메뉴) |
    | `reason` | `BASELINE` | `NOT_IN_MODEL` |
    | `closed` | 휴무일 | `true` (수량 0) |
    | `baseQty` | 영업일 | 출발점 수량 (모델: 과거 판매 기준값, 기준값: 같은 요일 평균) |
    | `factors` | `MODEL` 영업일 | 사장님에게 보여 줄 요인 최대 3개 `{ "시험 기간": 0.12, ... }` (몇 % 올리고 내렸나) |
    | `scheduleIds` | 모든 줄 | 그날 걸린 일정 번호 (없으면 빈 목록) |
    | `dataUntil` | 모든 줄 | 이번 예측에 쓴 판매의 마지막 날 (`historyTo`) |
    | `trainedUntil` | `MODEL` | 모델 학습 데이터의 마지막 날 |
- `modelVersion` 은 30자 이내입니다 (`demand_forecast.model_version`). 피처 구성이 같은 동안 고정 이름입니다 (예: `lgbm-v2`). 다시 학습해도 이름을 바꾸지 않고 `drivers.trainedUntil` 로 구분합니다. 임시 예측기는 `placeholder-ma` (서버는 `lgbm-v2` 를 쓰고, 임시 예측기는 코드에만 남아 있다).
- 예측 자체가 실패하면 수요 0 이 아니라 오류 응답(`{ code, message }`)을 돌려줍니다.

## 호출 · 오류

- `POST /forecast`, 헤더 `X-Internal-Token` 필요. 바로 계산해서 돌려줍니다 (작업 API `/jobs` 와 달리 접수 · 보고 단계가 없습니다).
- 오류가 나면 Spring 은 저장하지 않고 마지막 예측을 유지합니다.
- **기본 메뉴가 0개인 매장은 Spring 이 호출하지 않고 건너뜁니다.** `menus` 는 1개 이상이어야 해서 보내면 400 입니다.
- 저장 방식(실행마다 새 행, 가장 늦은 `dataAsOf` 를 쓴다)은 [AI 규칙 수요 예측](../../docs/rules/ai.md#수요-예측)에 있습니다.

| 상태 | `code` | 언제 | 재시도 |
|---|---|---|---|
| 400 | `INVALID_REQUEST` | 칸이 빠졌거나, 기간 순서가 틀렸거나, `targetTo` 가 `historyTo` + 14일을 넘거나, `dailySales` · `calendar` 에 빠진 날 · 겹친 날이 있거나, `qty` 가 0 ~ 99,999,999 정수가 아님 | 안 함. 요청을 만드는 쪽 오류다 |
| 400 | `HISTORY_TOO_SHORT` | 분석 기간이 예측기가 필요한 일수보다 짧음 (`lgbm-v2` 는 28일) | 안 함. 분석 기간 설정을 고친다 |
| 401 | `INVALID_INTERNAL_TOKEN` | 내부 토큰이 없거나 틀림 | 안 함. 토큰 설정을 고친다 |
| 500 | `FORECAST_FAILED` | 예측기가 실패했거나, 예측기 결과가 이 계약에 맞지 않음 | 함 |
| 503 | `FORECAST_NOT_READY` | 서버가 뜰 때 예측기(모델)를 불러오지 못함 | 함 |
| 500 | `INTERNAL_ERROR` | 그 밖의 서버 오류 | 함 |
| — | — | 연결 실패 · 시간 초과 (응답을 받지 못함) | 함. 예측은 저장하지 않는 계산이라 다시 보내도 문제가 없다 |

- 재시도는 짧게 몇 번만 합니다. 지금 Spring 은 첫 호출을 포함해 최대 3번, 1초 간격입니다 (`AgentForecastRunService` 의 상수). `FORECAST_FAILED` 중 "예측기 결과가 계약에 맞지 않음"은 같은 입력이면 다시 보내도 같게 실패합니다. 재시도해도 실패하면 마지막 예측을 유지하고 다음 예약 실행을 기다립니다.
- Spring 이 직접 만드는 코드 (`AgentForecastClient`). 응답에 쓸 수 있는 `code`(50자 이하 글자)가 없을 때 씁니다.

  | 코드 | 언제 | 재시도 |
  |---|---|---|
  | `AI_SERVICE_UNAVAILABLE` | 연결 실패 · 시간 초과 · 그 밖의 호출 오류, `code` 없는 5xx | 함 |
  | `AI_HTTP_<상태>` | `code` 없는 4xx (예: 프록시의 `AI_HTTP_413`). 401 은 본문을 읽지 못해 늘 `AI_HTTP_401` | 안 함 |
  | `AI_FORECAST_INVALID_RESPONSE` | 200 인데 본문을 읽을 수 없음 | 안 함 |
  | `AI_FORECAST_REQUEST_NOT_WRITABLE` | 요청을 JSON 으로 바꾸지 못함 (보내기 전) | 안 함 |
  | `AI_SERVICE_NOT_CONFIGURED` | 주소 · 토큰 미설정 (부르지 않음) | 안 함 |
