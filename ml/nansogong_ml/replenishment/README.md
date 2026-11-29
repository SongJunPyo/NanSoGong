# 재료 소모량 · 재고 운영 기준 · 발주 추천 (UF-09 · UF-12)

수요 예측(메뉴별 판매량)을 재료 소모량으로 바꾸고, 재고 · 입고 예정 · 배송 기간을 반영해 **발주 검토 기준 · 목표 확보 수량 · 추천 발주 수량**을 계산한다.

> 🚨 **미리보기용 계산이다.** 팀 규칙상 발주 필요량은 Spring이 계산한다 ([domain.md 발주 · 구매](../../../docs/rules/domain.md#발주--구매)). 이 문서는 Spring(`InventoryStockService` 주변)으로 옮길 때 쓰는 공식 정리다.
> DB는 읽기만 한다. `item.reorder_point` · `target_qty` · `policy_basis` 와 `purchase_order` 에 쓰지 않는다. 발주 생성은 사장님 승인(UF-19) 흐름이 한다.

```bash
bash ml/run.sh consumption   # 1. 재료별 예상 소모량 (+ 레시피 계산 확인)
bash ml/run.sh stock         # 2. 현재 재고 · 입고 예정
bash ml/run.sh policy        # 3 · 4. 운영 기준 · 추천 발주 미리보기
bash ml/run.sh simulate      # 5. 테스트 90일 발주 시뮬레이션
```

## 설정값

| 이름 (`config.py`) | 값 | 뜻 | Spring 설정 후보 |
|---|---|---|---|
| `REVIEW_DAYS` (R) | 7 | 검토 주기. 목표 확보 수량은 (L + R)일 치 | `app.replenishment.review-days` |
| `REORDER_EXTRA_DAYS` | 0 | 발주 검토 기준에 L일 말고 더 버틸 날 수. **0 = 요청 공식, 1 = 매일 점검 보완 공식** ([5단계](#5-검증-시뮬레이션)) · 미정 | `app.replenishment.reorder-extra-days` |
| `FORECAST_DAYS` | 14 | 예측을 받아 오는 날 수 (모델 최대) | — |
| `LOOKBACK_DAYS` | 90 | 옵션 선택 비율 · 주문 유형 비율을 구하는 과거 기간 | `app.replenishment.lookback-days` |

기준일 `as_of` = 계산하는 날 00:00 (한국 시간). 미리보기에서는 판매 데이터 마지막 날 다음 날을 쓴다.

## 1. 재료별 예상 소모량

**입력**

| 표 | 칸 |
|---|---|
| `demand_forecast` (지금은 `forecast_next_days()`) | `store_id` · `menu_id` · `target_date` · `predicted_qty` · `upper_qty` |
| `recipe_item` + `menu` | `menu_id` · `item_id` · `quantity` · `applies_to` · `valid_from` · `valid_to`, `menu.menu_type` |
| `sales_order` + `sales_order_item` | 최근 90일: `status` · `business_date` · `order_type`, `menu_id` · `quantity` · `canceled_quantity` · `options` |

**공식**

1. 순판매 = `quantity − canceled_quantity`. `CANCELED` · `REFUNDED` 주문과 `menu_id` 가 없는 줄은 뺀다
2. 옵션 선택 비율(기본 메뉴 m, 옵션 o) = Σ(`options[].qty` × 순판매) ÷ Σ 순판매. `options[].menuId` 로 옵션 메뉴를 찾는다
3. 매장 비율(m) = `DINE_IN` 순판매 ÷ (`DINE_IN` + `TAKEOUT` + `DELIVERY`) 순판매. `UNKNOWN` 은 뺀다. 메뉴 기록이 없으면 매장 평균, 그것도 없으면 0.5
4. 주문 유형 계수: `ALL` → 1 · `DINE_IN` → 매장 비율 · `TAKEOUT_DELIVERY` → 1 − 매장 비율
5. 메뉴 1개당 재료 사용량
   - 기본 메뉴 줄: `quantity` × 주문 유형 계수
   - 옵션 줄: 옵션 선택 비율 × `quantity`(기본 대비 증감량) × 주문 유형 계수 → 기본 메뉴 m 에 더한다
6. 날짜 d 에는 `valid_from ≤ d 00:00 < valid_to` 인 줄만 쓴다 (`valid_to` NULL = 끝 없음)
7. 예상 소모량(i, d) = Σ_m `predicted_qty`(m, d) × 사용량(m, i)
   상한 차이(i, d) = Σ_m (`upper_qty` − `predicted_qty`)(m, d) × 사용량(m, i)

**확인**: 최근 28일 실제 판매에 같은 사용량 표를 곱한 값 ÷ 장부 판매 차감(`SALE` + `CANCEL`) = 품목 36개 모두 0.985 ~ 1.029 (전체 1.000)

## 2. 현재 재고 · 입고 예정

**현재 재고** — [domain.md 재고](../../../docs/rules/domain.md) 규칙 그대로 (Spring `InventoryTransactionRepository` 와 같은 계산)

- = `as_of` 이하 가장 최근 `stock_count`(`INITIAL` · `COUNT`, `counted_at` 순)의 `counted_qty`
  \+ `counted_at` **초과** ~ `as_of` 이하에 발생(`occurred_at`)한 `inventory_transaction.qty_delta` 합
- 기준점이 없으면 **미설정(NULL)** → 발주 추천에서 빼고 따로 표시한다. 0으로 보지 않는다
- 음수여도 0으로 자르지 않는다

**입고 예정** — `purchase_order` · `purchase_order_item` · `receipt_item`

- 대상: `purchase_order.status` 가 `RECEIVED` · `CLOSED` · `CANCELED` 가 아닌 발주
- 줄별 남은 수량(관리 단위) = max(`quantity` − Σ `receipt_item.normal_qty`, 0) × `units_per_order`
  - `quantity` · `normal_qty` 는 둘 다 구매 단위다 (데모 장부 4,982건으로 확인)
  - **`line_status` 가 `RECEIVED` · `REJECTED` · `CLOSED_REMAINING` 이면 0.** 파손 · 오배송분이 '올 것'으로 남지 않게
- 배송 기간 안에 도착하는 입고 예정 = `expected_arrival ≤ as_of + L` 인 줄의 합 (도착일이 지난 줄 포함, `expected_arrival` NULL 은 빼고)
- 남은 수량이 있는데 `expected_arrival < as_of` 면 **도착 지연** 표시

## 3. 재고 운영 기준 (UF-09)

- L = `item.default_supplier_id` → `supplier.lead_time_days`, R = `REVIEW_DAYS`
- 예상 소모 D(n) = 기준일부터 n일 동안 예상 소모량 합
- 여유 재고 SS(n) = **√Σ(상한 차이²)** (n일, 제곱합의 제곱근). 비교용 단순 합 = Σ 상한 차이
  - 상한(`upper_qty`)은 '이보다 많이 팔릴 확률 10%' 값이다. 매일 상한만큼 팔리는 일은 드물어서, 날마다의 차이를 독립으로 보고 제곱합의 제곱근으로 합친다
  - 데모에서 단순 합은 RSS 의 약 2.8배, 목표 확보 수량은 약 21% 크다
- **발주 검토 기준 `reorder_point` = D(L + E) + SS(L + E)**, E = `REORDER_EXTRA_DAYS`
- **목표 확보 수량 `target_qty` = D(L + R) + SS(L + R)**
- `policy_basis` 에 넣을 근거 모양 (camelCase)
  `{"expectedUseLeadDays", "expectedUseTargetDays", "safetyStock", "incoming", "incomingWithinLead", "leadTimeDays", "reviewDays", "reorderPoint", "targetQty", "safetyMethod": "rss", "dataUntil"}`

## 4. 추천 발주 수량 (UF-12)

1. 발주 대상: (현재 재고 + 입고 예정 전체) ≤ `reorder_point`
2. 필요량 = `target_qty` − (현재 재고 + 배송 기간 안에 도착하는 입고 예정)
3. 추천 수량(구매 단위) = ceil(필요량 ÷ `item.pack_size`). 필요량 ≤ 0 이면 0
4. 도착 예정일 = 기준일 + L
5. 단가(구매 단위 1개) = 그 품목의 가장 최근 발주 줄 `unit_price` (취소 발주 제외). 없으면 `item.unit_cost` × `pack_size`. 총액 = 추천 수량 × 단가 (**배송비 제외**)

**예외 (추천에서 빼고 사유를 표시)**

| 조건 | 사유 |
|---|---|
| `is_active = false` | 사용 중지 |
| 현재 재고 미설정 | 재고 미설정 (초기 재고 · 실사 없음) |
| `default_supplier_id` NULL | 주 공급처 없음 |
| `lead_time_days` NULL | 배송 기간 미설정 |
| `pack_size` NULL | 구매 단위 크기 없음 |
| L + max(R, E) > 14 | 예측 기간 부족 |

이 품목을 쓰는 메뉴의 예측이 없으면 예상 소모 0으로 보고 발주하지 않는다.

## 5. 검증 (시뮬레이션)

데모 데이터 테스트 90일(2026-08-26 ~ 11-23), 품목 36개, 배송 기간 1일.

- 시작 재고는 첫날 추정 재고다. 실제 소모는 장부 `SALE` + `CANCEL` 이다
- 발주는 도착일 아침에 전량 도착한다고 본다
- 재고가 모자라면 품절로 세고, 못 판 만큼은 넘기지 않는다
- 예측은 테스트 기간을 빼고 학습한 모델로 만든다

| 방식 | 품절 (품목 × 일) | 못 판 비율 | 평균 재고 보유 일수 | 총 발주 금액 |
|---|---|---|---|---|
| A 요청 공식 · 예측 + RSS · 매일 점검 | 190 | 2.70% | 4.3 | 5,133만 원 |
| A 요청 공식 · 예측 + 단순 합 · 매일 점검 | 154 | 2.46% | 5.5 | 5,264만 원 |
| A 요청 공식 · 4주 평균 + RSS · 매일 점검 | 168 | 2.63% | 4.5 | 5,125만 원 |
| A 요청 공식 · 예측 + RSS · 7일마다 점검 | 843 | 23.73% | 3.5 | 3,616만 원 |
| **B 보완 공식 · 예측 + RSS · 매일 점검** (E = 1) | **11** | **0.08%** | 4.7 | 5,320만 원 |
| B 보완 공식 · 예측 + 단순 합 · 매일 점검 | 2 | 0.01% | 5.9 | 5,314만 원 |
| B 보완 공식 · 4주 평균 + RSS · 매일 점검 | 22 | 0.25% | 4.8 | 5,332만 원 |
| B 보완 공식 · 예측 + RSS · 7일마다 점검 (E = R) | 25 | 0.39% | 5.4 | 5,155만 원 |

- **요청 공식(검토 기준 = L일 치)은 점검과 점검 사이를 대비하지 못한다.** 재고가 기준보다 조금 많아 안 시킨 날, 그날 판매 뒤 재고가 다음 날 쓸 양보다 적어지면, 다음 날 시켜도 그 다음 날 도착이라 품절이 난다
  - 그래서 검토 기준은 '배송 기간 + 다음 점검까지'를 버텨야 한다: 매일 점검이면 L + 1일, 7일마다 점검이면 L + 7일 (= 목표 확보 수량)
- 보완 공식에서 **예측이 4주 평균보다 품절이 절반**(11 대 22)이다. 재고 보유 일수 · 발주 금액은 비슷하다
- 단순 합은 품절을 더 줄이지만(2), 재고를 25% 더 오래 들고 있다 (4.7 → 5.9일)
- 한계: 폐기 · 소비기한, 공급처 품절 · 배송 지연, 배송비 · 최소 주문 금액은 넣지 않았다
