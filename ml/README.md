# ml — 메뉴별 수요 예측 실험 환경 (구현-6-1)

요구사항: 판매 · 요일 · 시간대 · 날씨 · 특일 정보로 메뉴별 수요를 예측한다. **이동평균 baseline 으로 시작해 LightGBM 으로 고도화**하고,
**학습에 쓰지 않은 기간의 데이터**로 baseline 대비 오차를 검증한다.

## 실행

```bash
docker compose --profile ml up -d --build     # 처음 한 번은 --build (이미지 만들기)
```

- http://localhost:8888 (토큰: `.env` 의 `JUPYTER_TOKEN`, 기본 `nansogong`)
- 로컬 PostgreSQL 에 바로 붙는다: `from nansogong_ml.db import read_sql`
- 노트북은 `ml/notebooks/` 에 저장한다 (팀원과 공유됨). 원본 데이터 파일은 `ml/data/` 에 두고 커밋하지 않는다

## 메뉴별 수요 예측 (`nansogong_ml/forecast/`)

**매장 × 기본 메뉴 × 영업일 순판매 수량**을 예측한다 (매출 금액이 아니다). 결과는 `demand_forecast` 표 모양으로 만든다.

```bash
docker compose --profile ml build ml   # 처음 한 번 · requirements.txt 를 바꾼 뒤
bash ml/run.sh data       # 1. 데이터 준비 결과 확인
bash ml/run.sh features   # 2. 피처 확인 (미래 값 섞임 자동 확인 포함)
bash ml/run.sh train      # 3 · 4. 학습 · 테스트 성능 · 구간 적중률 → ml/data/models/<model_version>/ 저장
bash ml/run.sh predict    # 5. 다음 14일 예측 미리보기 (DB 에 쓰지 않는다)
bash ml/run.sh test       # 계산 규칙 단위 테스트 (DB 필요 없음)
```

- DB 접속 정보는 `.env` 에서 읽는다: `ML_DATABASE_URL` 이 있으면 그 주소, 없으면 `DB_URL` · `DB_USER` · `DB_PASSWORD` (서버와 같은 DB). DB 에서 **읽기만** 한다
- 모델 파일은 `ml/data/models/` 에 생긴다 (커밋하지 않는다)

| 파일 | 하는 일 |
|---|---|
| `data.py` | 순판매 = `quantity − canceled_quantity`. 취소 · 환불 주문, `menu_id` 없는 줄, 옵션(`OPTION`) 제외. 판매 없는 날 0 (메뉴 첫 판매일부터). 정기 휴무(`store.closed_days`) · 임시휴무(`TEMP_CLOSURE`) 표시 → 학습 제외. 오늘(아직 영업 중)은 뺀다 |
| `features.py` | 요일 · 주말 · 월 · 공휴일(`holidays` 라이브러리, 대체공휴일 포함), 과거 판매(기준값 대비 비율), 매장 · 메뉴 · 분류, 시험 · 방학 · 지역행사 0/1, 기타(`OTHER`) 일정은 예상 영향(`expected_impact`) 증가 · 감소 0/1 (`UNKNOWN` · 빈 값은 넣지 않음). 숨긴 일정 제외 |
| `train.py` | 시간순 분리(테스트 마지막 90일 · 검증 그 앞 30일). `poisson` 한 모델로 전 메뉴 → `predicted_qty`, `quantile` 0.1 · 0.9 → `lower_qty` · `upper_qty`. 확인 뒤 전체 기간으로 다시 학습해 저장 |
| `predict.py` | `forecast_next_days()` → 데이터 마지막 날 다음 날부터 14일 (1~7일 앞 · 8~14일 앞 모델). 휴무일은 모델 없이 0. `model_version` = `lgbm-v2-<데이터 마지막 날>`, `drivers` = `{baseQty, factors, scheduleIds, dataUntil}` |

- **모델은 두 벌이다.** 1~7일 앞 모델은 과거 판매를 7일 이상 전 값으로, 8~14일 앞 모델은 14일 이상 전 값으로 만든다. 그래서 오늘까지 데이터로 14일을 한 번에 예측하고, 예측값을 다시 입력으로 쓰지 않아 오차가 쌓이지 않는다. 15일 뒤부터는 예측하지 않는다
- **모델은 판매 개수가 아니라 '기준값(base)의 몇 배인지'를 배운다.** base = 최근 4주 같은 요일 평균. 개수를 그대로 넣으면 모델이 메뉴별 예전 평균 수준을 외워서, 판매가 늘어나는 매장에서 예측이 계속 8% 낮게 나왔다. 그래서 가격 · 과거 판매 개수는 피처에서 빼고 비율만 넣는다
- 날씨는 모델 입력이 아니다 ([AI 규칙 수요 예측](../docs/rules/ai.md#수요-예측)). 지난 날씨 기록 표도 만들지 않는다

## 재료 소모량 · 재고 운영 기준 · 발주 추천 (`nansogong_ml/replenishment/`)

예측 → 레시피 → 재료별 예상 소모량 → 재고 · 입고 예정 · 배송 기간 → 발주 검토 기준 · 목표 확보 수량 · 추천 발주 수량 (UF-09 · UF-12). **미리보기용**이고 DB 에 쓰지 않는다. 공식 · 예외 · 검증 결과는 [replenishment/README.md](nansogong_ml/replenishment/README.md) (Spring 으로 옮길 때 보는 문서).

```bash
bash ml/run.sh consumption | stock | policy | simulate
```

## 규칙

- 학습 · 검증 데이터는 **시간 순서로** 나눈다 (무작위 분할 금지: 미래 데이터로 과거를 맞히는 셈이 된다)
- baseline(이동평균)과 LightGBM 을 같은 검증 기간 · 같은 지표로 비교한다. 지표와 목표치는 팀이 정한다 (예: MAE, MAPE)
- 라이브러리를 추가하면 `requirements.txt` 를 고치고 `--build` 로 다시 만든다

## 서비스에 넣기 (#201 에서 정함)

- **실행 방식**: Spring 예측 스케줄러 → AI 서비스 `POST /forecast` → Spring 이 검증 · 저장 ([AI 규칙 수요 예측](../docs/rules/ai.md#수요-예측), 계약 [contracts/forecast/](../contracts/forecast/README.md)). 업무 DB 에 쓰는 것은 Spring 뿐이다. 이 폴더의 코드는 학습 · 성능 확인용이다.
- **예측기**: `ai/app/forecast/lightgbm_predictor.py` (요청 · 응답 모양) + `lgbm_core.py` (계산). 피처는 이 폴더의 `features.py` · `train.py` 와 **같은 계산**이다. 한쪽을 바꾸면 다른 쪽도 같이 바꾸고, 같은 데이터로 두 예측이 같은지 확인한다.
- **모델 파일**: `ai/models/lgbm-v2/` 에 커밋해서 AI 이미지에 넣는다. 재학습 주기가 생기면 S3 로 옮긴다.
- **모델 버전 이름**: 피처 구성이 같은 동안 고정 이름 `lgbm-v2` (피처가 바뀌면 `v3`). 학습 기준일은 응답 `drivers.trainedUntil`. 이 폴더가 저장하는 `lgbm-v2-<날짜>` 는 학습 결과 폴더 이름일 뿐이다.
- **분석 기간**: 28일(D − 27 ~ D). 메뉴별 받은 날이 14일 미만이면 그 메뉴는 `INSUFFICIENT_DATA`. 예측은 D + 14일까지.
- **학습에 없는 매장 · 메뉴**: 모델 대신 기준값(같은 요일 최근 평균)으로 예측하고 `drivers.method = BASELINE` 으로 구분한다.
  - 데모 3개 매장에서 하나를 빼고 학습해 그 매장을 예측하면 모델(WMAPE 33%)이 기준값(27%)보다 나빴다. 매장마다 주말 · 방학 반응 방향이 달라서다.
  - 모델이 아는 `store_id` · `menu_id` 는 학습한 DB(공용 dev DB 데모 데이터)의 번호다. 다른 DB(운영)에 같은 번호가 있으면 다른 매장을 아는 매장으로 착각하므로, 운영에 넣기 전에 그 DB 로 다시 학습한다.

### 다시 학습해서 서비스에 넣는 순서

1. `bash ml/run.sh train` → `ml/data/models/lgbm-v2-<날짜>/` 에 저장된다.
2. 그 폴더 내용을 `ai/models/lgbm-v2/` 로 복사해서 커밋한다 (피처가 바뀌었으면 새 이름 `lgbm-v3` 폴더와 예측기 상수를 함께 바꾼다).
3. 피처가 바뀐 새 버전이면 **새 버전으로 예측을 한 번 저장한 뒤** Spring 설정 `app.forecast.model-version` 을 바꾼다 (먼저 바꾸면 재고 · 발주가 예측을 못 읽는다, [AI 규칙 수요 예측](../docs/rules/ai.md#수요-예측)).
