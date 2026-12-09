# demo-data — 발표용 데모 데이터

발표 시나리오에 쓸 매장 · 메뉴 · 재고 · 매출 데이터를 **SQL 파일로 남겨 두는 곳**입니다.
prod 를 다시 만들어도(스택 삭제 → 재생성) 명령 한 줄로 같은 데이터를 다시 넣을 수 있습니다.

> 아직 표(엔티티)가 없어서 SQL 파일은 비어 있습니다. 그 표를 만든 사람이 Flyway 로 표를 만든 뒤 여기에 데모 데이터를 추가하고, 넣는 흐름(`load.sh`)은 인프라 담당(경모)이 관리합니다.

## 넣기

| 어디에 | 명령 |
|---|---|
| 내 PC (docker compose 의 postgres) | `bash infra/demo-data/load.sh local` |
| dev 서버 (팀 공용 온프레미스 DB) | `load.sh` 를 쓰지 않는다. 팀 전체가 같이 쓰는 DB 라 `00_reset.sql` 이 모두의 데모 데이터를 지운다 → 넣을 때는 팀과 먼저 맞춘다 |
| prod | SSM Session Manager 로 prod 서버 EC2 한 대에 접속 → `sudo bash /opt/nansogong/deploy/demo-data/load.sh aws` |

prod 서버에는 CodeDeploy 가 배포할 때마다 이 폴더를 함께 깔아 둡니다 (`.github/workflows/backend.yml`). 그래서 SQL 을 고친 뒤 `main` 에 머지 · 배포해야 prod 에서 새 SQL 을 쓸 수 있습니다.

## 파일 규칙

- 이름: `<두 자리 순서>_<영역>.sql` (예: `10_store.sql`, `20_menu.sql`, `30_inventory.sql`, `40_sales.sql`). **숫자 순서대로** 실행되므로 다른 표를 참조하는 데이터는 뒤 번호로
- 파일 하나가 한 트랜잭션입니다. 중간에 실패하면 그 파일은 통째로 취소되고 멈춥니다
- **여러 번 실행해도 결과가 같게** 씁니다 (리허설 중 다시 넣을 수 있게)
  - 고정 ID 를 쓰고 `INSERT ... ON CONFLICT (id) DO NOTHING`
  - 또는 파일 맨 위에서 데모 매장의 데이터를 지우고 다시 넣기 (`DELETE FROM ... WHERE store_id = 1`)
- 데모 대상은 `member.login_id`가 `demo-office` · `demo-office2` ~ `demo-office5`인 계정 5개와 그 매장이다. 다섯 매장은 모두 같은 모닝컵이다 (심사위원마다 계정 하나). `00_reset.sql`은 이 다섯 계정과 예전 데모 계정(`demo-campus` · `demo-home` · `demo-park` · `demo-station`)의 데이터만 지운다.
- 🚨 **매장 번호는 `demo-office` ~ `demo-office5` = 1 ~ 5, 기본 메뉴 번호는 매장마다 8개씩 1 ~ 40 으로 고정합니다** (`10_account_store.sql` · `30_menu_recipe.sql`, #348). 수요 예측 모델(`lgbm-v2`)이 매장 · 메뉴 번호를 피처로 쓰고, 학습 때 본 모닝컵 번호가 이것이기 때문입니다 (`ai/models/lgbm-v2/meta.json`). 번호가 다르면 모델 대신 같은 요일 평균(`BASELINE`)으로 예측합니다.
  - 🚨 그 번호를 데모가 아닌 행이 쓰고 있는 DB에서는 `10_account_store.sql` · `30_menu_recipe.sql` 이 실패하고 `load.sh` 가 **거기서 멈춥니다**. 그때는 `00_reset.sql` 이 이미 데모 데이터를 지운 뒤라 **데모 데이터가 모두 없는 상태**가 됩니다. `00_reset.sql`을 실행하기 전에 아래 두 쿼리가 **모두 0줄**인지 확인한다. 결과가 있으면 적재를 멈추고, 기존 매장·메뉴 정리 또는 현재 번호로 모델 재학습 중 어느 쪽으로 진행할지 팀과 결정한다.

    ```sql
    SELECT store_id FROM store WHERE store_id <= 5
      AND member_id NOT IN (
        SELECT member_id FROM member
        WHERE login_id IN ('demo-office', 'demo-office2', 'demo-office3', 'demo-office4', 'demo-office5', 'demo-campus', 'demo-home', 'demo-park', 'demo-station')
      );

    SELECT menu_id FROM menu WHERE menu_id <= 40
      AND store_id NOT IN (
        SELECT s.store_id FROM store s JOIN member m ON m.member_id = s.member_id
        WHERE m.login_id IN ('demo-office', 'demo-office2', 'demo-office3', 'demo-office4', 'demo-office5', 'demo-campus', 'demo-home', 'demo-park', 'demo-station')
      );
    ```

  - 사전 확인부터 전체 적재가 끝날 때까지 매장·메뉴 생성·변경 요청을 중지한다. 공용 DB는 팀과 작업 시간을 맞춘 뒤 진행한다.
  - 모델이 번호를 알아보는지는 넣은 뒤 예측 응답의 `drivers.method` 가 `MODEL` 인지로 확인합니다. 번호와 메뉴의 짝(1번 = 모닝컵 아메리카노 …)은 빈 DB에 넣었을 때의 순서와 같게 고정했습니다.
  - 넣은 뒤 자동 번호 카운터를 테이블의 최댓값과 현재 카운터 중 큰 값으로 맞춘다. 데모 초기화로 지운 번호도 새 매장·메뉴에 다시 발급하지 않는다.
- 비밀번호는 평문이 아니라 BCrypt 해시로 넣습니다 (서버의 `PasswordEncoder` 로 만든 값)
- 매출은 `generate_series` 로 최근 N주치를 만들면 날짜가 늘 "최근" 으로 유지됩니다

```sql
-- 40_sales.sql 예시 (표 이름 · 컬럼은 실제 엔티티에 맞춘다)
DELETE FROM sales WHERE store_id = 1;
INSERT INTO sales (store_id, menu_id, sold_at, quantity, amount)
SELECT 1, m.id, d + time '12:00', 10 + (random() * 20)::int, m.price * 10
FROM generate_series(current_date - 56, current_date - 1, interval '1 day') AS d
CROSS JOIN menu m WHERE m.store_id = 1;
```

## 시연 매장 모닝컵 (A, `demo-office` ~ `demo-office5`)

최종 시연 · 발표는 A 모닝컵으로 한다. 계정 5개(`demo-office` · `demo-office2` ~ `demo-office5`, 비밀번호 모두 같음)가 같은 매장 · 같은 3년 매출을 가진다. 매출은 `demo-office` 로 한 번 만들고 다른 매장에 그대로 복사한다 (`50_sales.sql`). 실제 토스 POS 는 `demo-office` 에만 연결한다. 적재한 시각 기준으로 매장마다 아래 상태가 된다.

| 영역 | 상태 | 파일 |
|---|---|---|
| 메뉴 | 8개 (실제 POS 와 같다). 음료 4: 아메리카노 · 카페라떼 · 바닐라라떼 · 콜드브루, 푸드 4: 에그샌드위치 · 크림치즈베이글 · 치즈케이크 · 초코쿠키. 옵션 샷 추가 | `30_menu_recipe.sql` |
| 품목 | 12개. 쇼핑몰(새벽곳간) 지정 상품 4개: 원두 · 우유 · 바닐라시럽 · 계란 | `20_supplier_item.sql` |
| 재고 | **부족 5개**: 우유(거의 바닥) · 바닐라시럽 · 계란(쇼핑몰) · 식빵 · 컵뚜껑(다온베이커리포장 전화 주문). 크림치즈 · 콜드브루원액은 넉넉히 남음. 나머지는 충분. 부족 품목에는 입고 예정 발주가 없다 | `60_inventory.sql` 8) |
| 메뉴 개선 대상 | 콜드브루(콜드브루원액 21일 전 30% 인상 → 원가율 37%, 이익 12% 감소) · 치즈케이크(원가율 42%). 목표 원가율: 음료 30 · 우유 음료 32 · 디저트 38 | `20` · `30` |
| 매출 | 월 2,700만 ~ 3,200만 원. 요일 · 시간대 · 공휴일 + 월 계절성, 메뉴 계절성(여름 콜드브루), 바닐라라떼 서서히 감소 | `50_sales.sql` |
| 쿠폰 | 평일 13 ~ 18시 음료 4개 1,000원 할인(4,000원 이상). 예산 15만 원(150장) 중 약 2/3 사용. 월 쿠폰 예산 30만 원. POS 플러그인이 읽는 조건 키(`menuIds` · `discountType` · `discountValue` · `daysOfWeek` · `timeRanges`)도 넣는다 | `45_coupon.sql` |
| 발주 추천 | 결정 전 발주 추천은 부족한 우유만 | `80_agent.sql` |

- 재고 부족 기준은 서버가 매일 04:30과 서버 시작 때 다시 정한다. 적재 SQL은 같은 방식(최근 90일 n일 소모의 95% 분위수)으로 기준을 어림해서 실사 수량을 정한다. 넣은 뒤 서버를 다시 시작하거나 다음 날 재고 화면에서 부족 5개를 확인한다.
- 금요일 · 토요일에 넣으면 서버가 주말 예측으로 기준을 낮춰 배송 0일 품목(식빵 · 컵뚜껑)이 부족에서 빠질 수 있다. 시연 전날(평일)에 넣는다.
- 재고는 넣은 시각에 고정된다. 데모 매출은 미리 만든 값이라 넣은 뒤에 재고가 더 줄지 않는다.

### 미래 판매 미리 만들기

시연 전날 밤에 넣고 시연 시각까지 매출이 이어지게 하려면 날짜와 재고 기준 시각을 넘긴다.

```bash
DEMO_SALES_THROUGH=2026-12-10 DEMO_STOCK_AT='2026-12-10 15:00' bash infra/demo-data/load.sh local
sudo DEMO_SALES_THROUGH=2026-12-10 DEMO_STOCK_AT='2026-12-10 15:00' bash /opt/nansogong/deploy/demo-data/load.sh aws   # prod (sudo 뒤에 둔다)
```

- `DEMO_SALES_THROUGH`: 이 날짜의 영업 끝까지 판매를 만든다. 매출 화면은 서버 현재 시각 전 주문만 보여 주므로 시각이 지나면서 매출이 늘어난다.
- `DEMO_STOCK_AT`: A 의 부족 5개를 이 시각의 재고로 맞춘다. 적재 뒤 ~ 이 시각 사이 판매만큼 실사 수량을 더 잡는다.
- 미래 주문은 쿠폰을 쓰지 않는다. 쿠폰 사용 한도는 시각과 관계없이 사용 기록을 세므로, 미리 쓰면 시연 중 실제 POS 쿠폰이 막힌다.

## 11월 말·12월 자금 캘린더 보완

- `optional/76_bank_demo_extension.sql`은 세 시연 회원(`demo-office`·`demo-campus`·`demo-home`)의 주 금융 계좌에 2026-11-24~2026-12-31 예시 거래를 추가한다. 정산은 기존 `sales_payment.expected_deposit_amount`의 날짜·카드사별 합계이며 월세·급여·공과금·POS 이용료는 파일에 명시한 시연 일정이다.
- 전체 초기화 없이 이 파일만 `psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/76_bank_demo_extension.sql`로 실행한다. 기본 `load.sh`는 이 하위 폴더를 실행하지 않는다. 기존 12월 전체 판매 시연 데이터가 있는 환경에서만 명시적으로 실행한다. 연결 정보는 기존 환경 설정을 사용하며 세 매장·주 계좌나 날짜별 근거가 없으면 실패한다. 임의 금액으로 채우지 않는다.
- 시연 회원 코드·매장 ID·선택 행이 각각 3개여야 하며 회원마다 매장과 주 계좌가 하나씩 선택되어야 한다. 날짜별 근거는 생성 예정 거래와 기존 거래 모두 `bank_account.is_included=true`인 계좌만 인정한다. 제외 계좌의 거래로 누락 날짜를 채운 것으로 보지 않으며 포함 설정 자체는 바꾸지 않는다.
- `UNIQUE(bank_account_id, external_txn_id)`로 재실행 중복을 막는다. 기존 거래·운영 비용·매출·대사 결과를 삭제하거나 변경하지 않는다. 계좌 잔액·실제 수신 시각·기존 수집 완료일도 바꾸지 않는다.
- [금융 출처 메타데이터](../../docs/rules/db.md#금융-출처-메타데이터)를 추가하여 미래 날짜도 시연 자료임을 밝힌다. 실제 CODEF·은행 수집 성공이나 미래의 실제 매출로 표시하지 않는다. 기존 API는 거래가 있는 날짜를 표시하고 거래 없는 미수신 날짜는 계속 null로 둔다.

## 실제 토스 POS 다시 연결 (모닝컵)

- 기본 적재는 토스 연동을 `DEMO-POS-…` 가맹점 · 플러그인 키 없음으로 다시 만든다. 그래서 실제 POS 플러그인은 401(`INVALID_PLUGIN_KEY`) · 403(`PLUGIN_KEY_MISMATCH`)을 받는다.
- `load.sh` 뒤에 같은 DB 에서 이 파일만 실행한다. `load.sh` 에 파일을 넘기면 그 파일만 실행한다.
  - 내 PC: `bash infra/demo-data/load.sh local optional/12_toss_pos_real_link.sql`
  - prod: 서버 EC2 에서 `sudo bash /opt/nansogong/deploy/demo-data/load.sh aws optional/12_toss_pos_real_link.sql`
  - 가맹점이 다르면 앞에 `PSQL_ARGS="-v merchant_id=…"` 를 붙인다 (prod 는 `sudo` 뒤).
- 이 파일은 모닝컵 토스 연동의 `external_store_id` 를 실제 merchantId 로 바꾼다. 같은 merchantId 를 쓰던 다른 데모 매장 연동은 연결 해제한다 (`DISCONNECTED`, `RELEASED-…`, 키 삭제). 데모가 아닌 매장 연동이 쓰고 있으면 `integration_id` · `store_id` 를 보여 주고 멈춘다. 그 연결은 앱에서 직접 해제한다. 실제 POS 메뉴 이름 → 데모 메뉴 연결도 더한다. 데모 판매가 쓰는 `M001…` 연결과 `auth_ref` 는 그대로 둔다.
- 실제 POS 는 `demo-office` 하나에만 연결한다 (가맹점 하나는 매장 하나에만 연결된다).
- 그다음 사장님 앱(`demo-office`)에서 플러그인 키를 다시 발급해 POS 플러그인 설정에 넣는다. 키는 해시만 저장해서 SQL 로 넣을 수 없다.
- 플러그인은 장바구니 메뉴 이름으로 메뉴를 찾는다. 실제 POS 에 메뉴를 더 만들면 파일의 이름 목록에 같은 이름으로 더한다.

## 🚨 주의

- 데모 데이터는 Flyway(`backend/src/main/resources/db/migration`)에 넣지 않습니다. 넣으면 모든 환경 · 테스트에 데모 데이터가 들어갑니다
- 진짜 개인정보 · 실제 사업자번호를 넣지 않습니다 (목업의 정상 사업자번호를 쓴다: `mock/README.md`)

## 12월 매출 데모 보충

- 기본 `50_sales.sql`은 실행일의 어제까지 최근 1095일과 오늘 적재 시각(15분 전)까지의 주문을 생성한다. `optional/76_bank_demo_extension.sql`의 12월 31일 범위는 은행 거래 예시이며 판매 주문을 생성하지 않는다.
- `optional/51_sales_demo_extension.sql`은 기존 세 데모 계정의 데모 POS에 2026-12-03~12-31 주문·판매 줄·결제 기록만 보충한다. 앱과 같은 개발 DB에 연결한 `psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/51_sales_demo_extension.sql`로 명시적으로 실행한다. 전체 `load.sh`·초기화 SQL은 실행하지 않는다.
- 이미 데모 주문이 있는 날짜는 건너뛰며 결제도 이번 배치의 주문에만 생성한다. 기존 주문 금액·결제·재고 장부·계좌·수신 완료일은 보존한다. 추가 쿠폰 사용 이벤트와 재고 장부는 만들지 않는다.
- 보충 판매 줄은 `NEEDS_FIX`·`processing_error=DEMO_SALES_ONLY`로 구분하고 자동 재시도·직접 재고 차감에서 제외한다. 원가는 미확인으로 유지한다. 이전 버전으로 실행했으면 백엔드 반영 후 같은 선택 SQL을 다시 실행한다. 보충 범위의 데모 주문 중 장부가 없는 줄만 이 상태로 바로잡고, 장부가 있는 줄과 그 상태는 보존한다. 전체 적재(`load.sh`의 `50_sales`→`60_inventory`)는 기존 방식대로 장부와 함께 생성한다.
- 추가 주문의 `raw_payload.demo=true`는 시연 자료다. 미래 데이터가 미리 저장돼도 매출 현황은 서버 현재 시각 이전의 주문·승인·취소만 집계한다. 실제 토스 수집·재고/원가 반영 검증은 별도다.
