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

## 아직 정하지 않은 것 (팀 결정 필요)

학습한 모델을 **서비스에서 어떻게 돌릴지**는 요구사항에 없습니다. 둘 중 하나를 고른 뒤 이 README 에 적어 주세요.

| 방식 | 내용 | 장단점 |
|---|---|---|
| A. Python 배치 | 이 폴더의 코드를 스케줄로 돌려(예: 매일 새벽) 예측 결과를 DB 표에 저장 → Spring 은 표만 읽는다 | 구현이 단순하고 Python 생태계를 그대로 씀 / 배치 실행 환경(ECS 예약 작업 등)이 하나 더 필요 |
| B. Java 추론 | Python 으로 학습한 모델 파일을 Spring 에서 `lightgbm4j` 로 불러 예측 | 서버 하나로 끝남 / 네이티브 라이브러리 · 버전 맞추기가 까다로움 |

요구사항의 "스케줄러로 주기 실행 후 결과 저장" 에는 A 가 더 자연스럽습니다.
