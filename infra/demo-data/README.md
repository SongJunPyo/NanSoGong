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
  - 또는 파일 맨 위에서 데모 매장의 데이터를 지우고 다시 넣기 (`DELETE FROM ... WHERE store_id = 9001`)
- 데모 계정 · 매장은 진짜 데이터와 섞이지 않게 눈에 띄는 고정 ID (예: 매장 `9001`, 사장님 계정 `demo@nansogong.local`)
- 🚨 **데모 매장 번호는 1 · 2 · 3, 기본 메뉴 번호는 1 ~ 23 으로 고정합니다** (`10_account_store.sql` · `30_menu_recipe.sql`, #348). 수요 예측 모델(`lgbm-v2`)이 매장 · 메뉴 번호를 피처로 쓰고, 학습 때 본 번호가 이것이기 때문입니다 (`ai/models/lgbm-v2/meta.json`). 번호가 다르면 모델 대신 같은 요일 평균(`BASELINE`)으로 예측합니다.
  - 🚨 그 번호를 데모가 아닌 행이 쓰고 있는 DB에서는 `10_account_store.sql` · `30_menu_recipe.sql` 이 실패하고 `load.sh` 가 **거기서 멈춥니다**. 그때는 `00_reset.sql` 이 이미 데모 데이터를 지운 뒤라 **데모 데이터가 모두 없는 상태**가 됩니다. 넣기 전에 그 DB의 `store` 1 ~ 3 · `menu` 1 ~ 23 이 비어 있거나 데모 것인지 확인합니다:
    `SELECT store_id FROM store WHERE store_id <= 3 AND member_id NOT IN (SELECT member_id FROM member WHERE login_id LIKE 'demo-%');` (메뉴도 같은 방법). 비어 있지 않으면 넣지 말고 팀과 상의합니다.
  - 모델이 번호를 알아보는지는 넣은 뒤 예측 응답의 `drivers.method` 가 `MODEL` 인지로 확인합니다. 번호와 메뉴의 짝(1번 = 모닝컵 아메리카노 …)은 빈 DB에 넣었을 때의 순서와 같게 고정했습니다.
  - 넣은 뒤 자동 번호 카운터를 `max(id)` 로 맞춥니다. 사장님이 새로 만드는 매장 · 메뉴는 그 뒤 번호를 받습니다.
- 비밀번호는 평문이 아니라 BCrypt 해시로 넣습니다 (서버의 `PasswordEncoder` 로 만든 값)
- 매출은 `generate_series` 로 최근 N주치를 만들면 날짜가 늘 "최근" 으로 유지됩니다

```sql
-- 40_sales.sql 예시 (표 이름 · 컬럼은 실제 엔티티에 맞춘다)
DELETE FROM sales WHERE store_id = 9001;
INSERT INTO sales (store_id, menu_id, sold_at, quantity, amount)
SELECT 9001, m.id, d + time '12:00', 10 + (random() * 20)::int, m.price * 10
FROM generate_series(current_date - 56, current_date - 1, interval '1 day') AS d
CROSS JOIN menu m WHERE m.store_id = 9001;
```

## 11월 말·12월 자금 캘린더 보완

- `optional/76_bank_demo_extension.sql`은 세 시연 회원(`demo-office`·`demo-campus`·`demo-home`)의 주 금융 계좌에 2026-11-24~2026-12-31 예시 거래를 추가한다. 정산은 기존 `sales_payment.expected_deposit_amount`의 날짜·카드사별 합계이며 월세·급여·공과금·POS 이용료는 파일에 명시한 시연 일정이다.
- 전체 초기화 없이 이 파일만 `psql -v ON_ERROR_STOP=1 --single-transaction -f infra/demo-data/optional/76_bank_demo_extension.sql`로 실행한다. 기본 `load.sh`는 이 하위 폴더를 실행하지 않는다. 기존 12월 전체 판매 시연 데이터가 있는 환경에서만 명시적으로 실행한다. 연결 정보는 기존 환경 설정을 사용하며 세 매장·주 계좌나 날짜별 근거가 없으면 실패한다. 임의 금액으로 채우지 않는다.
- 시연 회원 코드·매장 ID·선택 행이 각각 3개여야 하며 회원마다 매장과 주 계좌가 하나씩 선택되어야 한다. 날짜별 근거는 생성 예정 거래와 기존 거래 모두 `bank_account.is_included=true`인 계좌만 인정한다. 제외 계좌의 거래로 누락 날짜를 채운 것으로 보지 않으며 포함 설정 자체는 바꾸지 않는다.
- `UNIQUE(bank_account_id, external_txn_id)`로 재실행 중복을 막는다. 기존 거래·운영 비용·매출·대사 결과를 삭제하거나 변경하지 않는다. 계좌 잔액·실제 수신 시각·기존 수집 완료일도 바꾸지 않는다.
- [금융 출처 메타데이터](../../docs/rules/db.md#금융-출처-메타데이터)를 추가하여 미래 날짜도 시연 자료임을 밝힌다. 실제 CODEF·은행 수집 성공이나 미래의 실제 매출로 표시하지 않는다. 기존 API는 거래가 있는 날짜를 표시하고 거래 없는 미수신 날짜는 계속 null로 둔다.

## 🚨 주의

- 데모 데이터는 Flyway(`backend/src/main/resources/db/migration`)에 넣지 않습니다. 넣으면 모든 환경 · 테스트에 데모 데이터가 들어갑니다
- 진짜 개인정보 · 실제 사업자번호를 넣지 않습니다 (목업의 정상 사업자번호를 쓴다: `mock/README.md`)
