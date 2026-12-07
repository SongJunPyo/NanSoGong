# DB 규칙

PostgreSQL 17 · Flyway 규칙입니다. 표 · 칸 이름이 궁금하면 추측하지 말고 [전체 표 구조](../pjt_source/store-agent-db.sql)를 봅니다. 34개 표의 현재 스키마입니다. 처음 27개 표는 `V202611241000__create_store_agent_schema.sql`, 그 뒤 변경은 이후 마이그레이션(`V202611261001` 사업자번호 UQ, `V202611262100` `ai_job`, `V202611271730` 제안 버전 UQ, `V202611302100` 비용 재시도·처리 이력 및 `expense_confirmation`, `V202611302200` 메뉴 카테고리 · 시즌 · 삭제 · 가격 기록, `V202611302300` 메뉴 설정, `V202612011150` 수요 예측 `data_as_of` · UQ, `V202612011700` 수요 예측 실행 확인 인덱스, `V202612011400` 그룹별 목표 원가율 · 메뉴 개선 추천 작업 종류, `V202612031150` 품목 부족 기준 설정 칸, `V202612031258` 재고 장부 매장 · 발생 시각 인덱스, `V202612041500` 연동 POS 플러그인 키, `V202612041510` 쿠폰 적용 예약 `coupon_apply_hold`, `V202612041700` 회원별 매출 AI 분석 설정 `agent_analysis_setting`, `V202612041800` 판매 항목 주문 유형 `sales_order_item.order_type`, `V202612041915` 재고 장부 품목 · 발생 시각 인덱스, `V202612042038` 쿠폰 관리 상태·변경 버전, `V202612051800` 거래처 제휴 쇼핑몰 키, `V202612060400` 쇼핑몰 주문 대기 줄 승인 · 배송비, `V202612071500` 단골 가게 제안 `SYSTEM_GENERATED` · 발주 금액 NULL 허용 · 단골 가게 주문 대기)에 있습니다. 설명은 [표 설계 설명](../pjt_source/store-agent-db-desc.md)에 있습니다.

- 업무 규칙(차감 계산 · 결제 상태 전이 등)은 [도메인 규칙](domain.md)에 씁니다.
- AI 작업 상태 저장 방식은 [AI 규칙](ai.md#상태-저장--재개)에 씁니다.

## 표 만들기 · 바꾸기 (Flyway)

- 표는 **SQL 마이그레이션으로만** 만든다 (`ddl-auto: validate`). 엔티티만 만들고 SQL을 빠뜨리지 않는다.
- 파일 이름: `backend/src/main/resources/db/migration/V<연월일시분>__<snake_case 설명>.sql` (예: `V202611241030__create_member_store.sql`)
- 🚨 **이미 머지된 마이그레이션 파일은 절대 고치지 않는다.** 바꿀 내용은 새 파일로 만든다.
- 공용 표(member · store · 판매 · 메뉴 · 품목)의 칸을 바꿀 때는 새 마이그레이션을 만들고, 사용자에게 "팀 공유 필요"라고 알린다.
- 표를 바꾸면 [`store-agent-db.sql`](../pjt_source/store-agent-db.sql)에도 같은 변경을 반영한다.
- 새 표를 만들면 `infra/demo-data/` 에 데모 데이터 SQL도 추가할지 사용자에게 묻는다.
- 상태 코드를 늘릴 때는 새 마이그레이션으로 `CHECK` 를 바꾼다.
- 스키마 파일이 있다는 것과 실행 중인 DB에 적용됐다는 것은 다르다. 둘을 구분해서 보고한다.

### 환경별 DB · Flyway

| 환경 | DB | Flyway |
|---|---|---|
| 내 PC | docker compose 의 postgres 컨테이너 (기본) 또는 `.env` 의 `DB_URL` | 켜짐 · 기본 검증 |
| dev 서버 | 팀 공용 온프레미스 PostgreSQL 17 (Secrets Manager `nansogong/dev` 의 `DB_URL`) | 켜짐 · `application-dev.yml` 에서 코드에 없는 적용 기록(`*:missing`)을 무시 |
| prod 서버 | RDS PostgreSQL 17 (prod 스택이 연결) | 켜짐 · 기본 검증 |

- 🚨 **새 마이그레이션은 머지 전까지 로컬 컨테이너 DB에서만 실행한다.** 공용 DB에 먼저 적용하면 그 파일이 없는 팀원 PC 서버는 Flyway 검증에 실패해서 뜨지 않는다 (dev 서버는 위 설정으로 무시한다).
- 공용 DB에 이미 적용된 마이그레이션 파일은 머지 전이라도 고치지 않는다. 체크섬이 달라져서 dev 서버까지 막힌다. 바꿀 내용은 새 파일로 만든다.

## 이름 · 타입

| 대상 | 규칙 |
|---|---|
| 표 · 칸 이름 | 표는 **단수** snake_case 소문자 (`menu`, `sales_order_item`). PK는 **`<표>_id`** (`menu.menu_id`). FK는 참조하는 PK와 같은 이름 (`sales_order_item.menu_id`). 역할이 있으면 `<역할>_<표>_id` (`parent_menu_id`, `default_supplier_id`) |
| ID | `BIGINT GENERATED ALWAYS AS IDENTITY` |
| 금액 | `DECIMAL(19,2)` / `BigDecimal` |
| 관리 단위당 단가 | `DECIMAL(19,4)` / `BigDecimal` (`item.unit_cost`, `item_cost.unit_cost`, `inventory_transaction.unit_cost`). 1g · 1ml 단가는 소수점 둘째 자리에서 끊으면 오차가 커서 따로 둔다 |
| 재고 · 레시피 수량 | `DECIMAL(19,3)` / `BigDecimal` (예: 18.5g) |
| 판매 수량 | `INTEGER` (잔 수는 정수) |
| 시간 | `TIMESTAMPTZ`. 매출 집계용 영업일은 한국 시간 기준 `business_date DATE` 칸을 따로 둔다 |
| 상태 값 | DB · API 모두 영어 대문자 코드 (`NEEDS_FIX`) + DB `CHECK`. 한글 표시는 프론트가 바꾼다 |
| JSONB 칸 | 안의 키는 camelCase (`posMenuCode`). 칸 수를 줄이는 대신 **안의 구조는 백엔드 DTO로 고정하고 저장 전에 검증**한다. 비밀값(토큰 · 세션 원문)은 넣지 않는다 |

## 매장 분리

> 마이그레이션 · 설계 SQL의 주석에 있는 "AGENTS.md 3-2"는 이 절을 가리킵니다. 머지된 마이그레이션은 고칠 수 없어서 주석은 그대로 둡니다.

- `member` 를 뺀 **모든 표에 `store_id`** 를 둔다. 하위 표(`sales_order_item`, `inventory_transaction`, `approval` …)에도 부모 행과 같은 값을 넣는다.
- 서비스 맨 앞에서 `StoreService.checkOwner(memberId, storeId)` 로 내 매장인지 확인한다. 남의 매장이면 403을 돌려준다.
- `memberId` · `storeId` 는 인증된 서버 컨텍스트에서 정한다. 요청 본문이나 LLM 출력으로 정하지 않는다.
- 여러 매장을 한 번에 읽는 곳은 운영 상황판(Grafana) 하나다. 앱 API 가 아니라 읽기 전용 계정 `grafana_ro` 로만 읽고, 개인정보 칸은 권한을 주지 않는다 ([infra/README.md 운영 현황 상황판](../../infra/README.md#운영-현황-상황판)). 상황판이 읽는 칸의 이름 · 값을 바꾸면 [`infra/grafana-db/init.sql`](../../infra/grafana-db/init.sql) 허용 목록과 상황판 쿼리도 같은 PR 에서 고친다.

## 칸 계약 (공용 표)

업무에서 이 칸들을 어떻게 쓰는지는 [도메인 규칙](domain.md)에 있습니다. 여기서는 칸과 값의 모양만 정합니다.

### 회원 · 매장

- `store.biz_reg_no`는 모든 계정에서 유일하다. 기존 복합 UQ도 유지한다. 기존 중복이 있으면 마이그레이션이 중단되며 자동 삭제·병합하지 않는다.
- 가입에서 서버가 진위 일치·계속사업자를 재확인한 매장만 `VERIFIED`와 `verified_at`을 저장한다.
- `member.phone_verified_at`은 서버 휴대전화 인증 증명의 확인 시각이다. 현재 개발용 인증 여부는 [가입 계약](backend.md#회원가입--로그인--매장-저장)을 따른다.
- `store.onboarding_status.storeBasics`는 매장 기본정보 저장 여부다. 다른 초기 설정 키는 보존한다.
- `store.coupon_settings` 키: `goal`(코드) · `monthlyBudget`(원, 숫자) · `excludedMenuIds`(숫자 배열) · `excludedHours`(`[{start, end}]`, `"HH:mm"`) · `readjustLimit`(1 ~ 2). 구조와 검증은 쿠폰 쪽(`CouponSettingsService`)이 맡고, 매장 쪽은 원본만 읽고 쓴다 ([쿠폰](domain.md#쿠폰)).

### 레시피 저장 버전 `recipe_version`

- `recipe_version`은 메뉴 또는 옵션 레시피의 저장 한 번을 기록한다 (#414). `recipe_version_id` PK, `store_id` · `menu_id` FK, `saved_at` 필수, `suggestion_id` nullable FK다. 옵션을 빈 목록으로 저장해도 버전 행을 남긴다. 새 `recipe_item.recipe_version_id`는 해당 저장 버전 FK이며, 마이그레이션 전 레시피 행에는 값이 없다. 기존 `recipe_item.valid_from`/`valid_to`는 판매 시각별 적용 판단에 그대로 쓴다. `V202612041600__create_recipe_version.sql`에서 추가한다.

### 품목 · 연동

- `item.unit` 값은 `G` · `ML` · `EA` 3개뿐이다.
- `item.pack_size` 는 구매 단위 1개가 관리 단위로 얼마인지를 담는다 (원두 1봉 = `1000` G).
- 단가는 항상 **관리 단위 1당 가격**이다 (원두 1g당 25원). 단가 이력은 `item_cost`, 현재 단가 캐시는 `item.unit_cost` 에 둔다.
- 부족 기준(발주 검토 기준) 칸 (#327): `item.reorder_point` 는 **최종 기준**이다. `reorder_mode`(`AUTO` · `MANUAL`, 기본 `AUTO`) · `reorder_buffer_days`(`SMALLINT` 0 ~ 7, 기본 1) · `manual_reorder_point`(`DECIMAL(19,3)`, `MANUAL` 일 때만 있음 — CHECK `ck_item_reorder_manual`). 자동값은 `policy_basis.autoReorderPoint` 에 둔다. `expected_daily_use`(`DECIMAL(19,3)`, 0 보다 큼 — CHECK `ck_item_expected_daily_use`, NULL 이면 모름)는 판매 기록 7일 미만 품목의 자동값에 쓰는 사장님 하루 예상 사용량이다. `order_cycle_days`(`SMALLINT` 1 ~ 7, 기본 7)는 주문 주기로, 목표 확보 수량(`target_qty`)을 (배송 기간 + 이 값)일 치로 잡는다. 계산 · 우선순위는 [domain.md 재고 계산](domain.md#재고-계산) 17 · 18. 메뉴 쪽 `menu.expected_daily_sales`(`INTEGER`, 0 보다 큼 — CHECK `ck_menu_expected_daily_sales`, NULL 이면 모름)는 예측 없는 신메뉴 몫을 채울 때 쓰는 하루 예상 판매량(개 · 잔)이다.
- `integration` 칸
  - 계약 칸: `store_id`, `provider` (`TOSS_PLACE` · `OPEN_BANKING` · `SUPPLIER`), `status`, `external_store_id`, `auth_ref`, `last_synced_at`, `last_error`, `sync_state.order.completeThrough`
  - `sync_state`는 JSON 객체다. 판매 완료일은 `{"order":{"completeThrough":"YYYY-MM-DD"}}` 모양의 한국 날짜 문자열로 저장한다 (#296). 없으면 완료일 미확인이다. 기존의 다른 종류·키는 보존한다. 조회·기록 규칙은 [판매 수집 완료일](domain.md#판매-수집-완료일)에 있다. 기존 JSONB 칸을 매핑하므로 표 구조 변경은 없다.
  - 설계 칸: `external_user_ref`, `token_expires_at`, `data_scope`, `capabilities`, `connected_at`, `disconnected_at`, `sync_state`의 나머지 키
- **인증값 원문(키 · 토큰 · 로그인 세션)은 DB에 넣지 않는다.** `auth_ref` 에는 저장 위치의 참조만 넣는다.
- 재로그인 · 재인증이 필요하면 `integration.status = EXPIRED` 로 표시한다.
- 쇼핑몰 연결(`SUPPLIER`, #465): `external_store_id = {mallKey}:store:{storeId}` (기존 `UNIQUE (provider, external_store_id)` 로 매장 · 쇼핑몰당 행 하나), `external_user_ref` = 쇼핑몰 계정, `token_expires_at` = 연결 토큰 만료, `auth_ref = redis:integration:mall-token:{storeId}:{mallKey}`. 토큰 암호문은 그 Redis 키에만 있다 ([쇼핑몰 연결](domain.md#쇼핑몰-연결)). 표 구조 변경은 없다.

### 금융 출처 메타데이터

- `integration.sync_state.financeData`는 `{ "source": "DEMO", "demoThrough": "YYYY-MM-DD" }`인 시연 출처 표시용 객체다. 서버·데모 적재기만 기록하고 다른 `sync_state` 키를 보존한다. 신규 칸이나 스키마 변경은 없다.
- `demoThrough`는 시연 시나리오의 마지막 날짜이며 미래 날짜도 허용한다. `last_synced_at` 또는 실제 수집 `completeThrough`를 미래로 올리지 않는다. 출처·날짜 누락·잘못된 날짜·다른 출처 혼합은 미검증으로 처리한다.
- 입출금 중복은 기존 `UNIQUE(bank_account_id, external_txn_id)`로 차단한다. 시연 보완 스크립트는 시연 회원·금융 연동·주 계좌만 대상으로 하고 기존 거래·운영 비용·POS 매출을 삭제하거나 다시 만들지 않는다.

### 판매 항목 `sales_order_item`

POS 원본 JSON은 `sales_order.raw_payload` (JSONB)에 **주문 단위로 통째로** 보관합니다.

| 칸 | 타입 · 제약 | 뜻 |
|---|---|---|
| `sales_order_id` | `BIGINT NOT NULL` FK | 주문 |
| `store_id` | `BIGINT NOT NULL` FK | 매장 (주문과 같은 값) |
| `line_no` | `INTEGER NOT NULL`, `UNIQUE (sales_order_id, line_no)` | 주문 안의 줄 번호. 같은 메뉴 · 옵션 줄을 합친 뒤 1부터 매긴다 (POS 줄 번호와 다를 수 있다) |
| `pos_menu_code` | `VARCHAR(100) NOT NULL` | POS 코드 원문 |
| `menu_id` | `BIGINT` FK, NULL 가능 | `resolve` 결과. 못 찾으면 NULL |
| `menu_name` | `VARCHAR(100) NOT NULL` | 판매 당시 이름 |
| `quantity` | `INTEGER NOT NULL CHECK (> 0)` | 판매 수량 |
| `canceled_quantity` | `INTEGER NOT NULL DEFAULT 0` | 누적 취소 수량 |
| `unit_price` | `DECIMAL(19,2) NOT NULL` | 메뉴 1개 가격 (옵션 제외) |
| `option_price` | `DECIMAL(19,2) NOT NULL DEFAULT 0` | 메뉴 1개당 옵션 가격 합 |
| `discount_amount` | `DECIMAL(19,2) NOT NULL DEFAULT 0` | 할인 |
| `amount` | `DECIMAL(19,2) NOT NULL` | 실제 결제된 줄 금액 |
| `refunded_amount` | `DECIMAL(19,2) NOT NULL DEFAULT 0` | 항목 누적 환불액 |
| `options` | `JSONB NOT NULL DEFAULT '[]'` | 옵션 배열 (아래) |
| `order_type` | `VARCHAR(10)` NULL 가능, `CHECK (DINE_IN · TAKEOUT · DELIVERY · UNKNOWN)` | 이 줄의 주문 유형 (POS 가 줄마다 줄 때, 예: 토스 `diningOption`). NULL 이면 `sales_order.order_type` 을 따른다. 재고 차감이 매장 · 포장 전용 레시피 줄을 고를 때 쓴다 |
| `deduct_status` | `VARCHAR(20) NOT NULL DEFAULT 'PENDING'` | 재고 차감 상태 (`PENDING` · `DONE` · `NEEDS_FIX` · `SKIPPED`) |
| `processing_error` | `VARCHAR(255)` | `NEEDS_FIX` 사유 (메뉴 미연결 · 레시피 누락 등) |

`options` 모양:

```json
[{ "code": "OPT_SHOT", "name": "샷 추가", "qty": 1, "price": 500, "menuId": 31 }]
```

| 키 | 뜻 | 채우는 곳 |
|---|---|---|
| `code` · `name` | POS 옵션 코드 원문 · 판매 당시 옵션 이름 | 매출 도메인 (POS 저장) |
| `qty` | **메뉴 1개당** 옵션 수량 | 매출 도메인 |
| `price` | 옵션 1개 가격 | 매출 도메인 |
| `menuId` | `resolve` 로 찾은 옵션 메뉴 (`parent_menu_id` 가 있는 메뉴). 못 찾으면 `null` | 메뉴 도메인 (`resolve` 결과) |

중복 방지를 위해 `inventory_transaction` 의 UQ는 `(idempotency_key, item_id)` 입니다. 판매 1건이 재료 여러 행을 만들기 때문입니다.

### 발주 · 결제 · 제안 · 실행

| 표.칸 | 타입 · 값 | 담는 것 |
|---|---|---|
| `item.purchase_config` | JSONB | 기본 거래처 구매 설정: 기본 상품 코드 · URL, 옵션, 쇼핑몰 검색어, 관리 단위당 최대 가격, 허용 가격 상승률, 대체 허용 브랜드 · 규격 · 보관 방식. 키 · 검증은 [domain.md 거래처 · 품목 구매 설정](domain.md#거래처--품목-구매-설정) 7 |
| `supplier.order_channel` | `API` · `BROWSER` · `MANUAL` (기본 `MANUAL`) | 거래처 주문 방식. 오프라인 거래처는 `MANUAL`(단골 가게)만 쓴다. `API` 는 값만 남아 있고 쓰지 않는다 (#552, 제거는 #553) |
| `supplier.mall_key` | `VARCHAR(50)`, NULL 허용, 매장 안에서 유일 (부분 UNIQUE `uq_supplier_store_mall_key`) | 제휴 쇼핑몰 키 (설정 `app.purchase.partner-malls` 의 `key`). 그 쇼핑몰 거래처면 값. 등록 · 수정과 제휴몰 후보 승인 때 만드는 `DISCOVERED` 거래처가 채운다 ([domain.md 거래처 · 품목 구매 설정](domain.md#거래처--품목-구매-설정) 11) |
| `purchase_order.order_method` | `BROWSER` 포함 | 주문 방식 |
| `purchase_order.subtotal` · `total_amount`, `purchase_order_item.unit_price` | `DECIMAL(19,2)`, NULL 허용 | 단가를 모르는 단골 가게 주문 대기(결과 입력 전)만 NULL. 0원으로 채우지 않는다. 결과를 입력하면 채워진다 (#423) |
| `purchase_order.payment_status` | `PENDING` · `PAID` · `FAILED` · `UNKNOWN` · `NOT_REQUIRED` (기본 `PENDING`) | 주문 상태(`status`)와 별개인 결제 상태 |
| `purchase_order.paid_amount` · `paid_at` | `DECIMAL(19,2)` · `TIMESTAMPTZ` | 결제 완료가 확인된 금액 · 시각 |
| `purchase_order_item.product_options` | JSONB | 주문할 때 선택한 상품 옵션 사본 (옵션 코드, 용량, 묶음 구성, 냉장 · 멸균) |
| `purchase_order_item.approval_id` · `shipping_fee` | `BIGINT` FK `approval` · `DECIMAL(19,2)`, NULL 허용. 승인 하나에 줄 하나 (부분 UNIQUE `uq_purchase_order_item_approval`) | 쇼핑몰 주문 대기 줄의 승인 · 그 후보를 따로 샀을 때의 배송비 (금액 상한 계산용). 그 밖의 줄은 NULL. 주문 대기 발주(쇼핑몰 `BROWSER` · 단골 가게 `MANUAL`)는 `purchase_order.approval_id` 가 NULL 이고 매장 · 거래처마다 하나다 (부분 UNIQUE `uq_purchase_order_open_queue`) ([domain.md 온라인 쇼핑몰 주문 대기 · 주문서](domain.md#온라인-쇼핑몰-주문-대기--주문서) 1) |
| `suggestion.change_source` | `AI_GENERATED` · `OWNER_EDITED` · `REGENERATE_REQUESTED` · `REANALYZED` · `SYSTEM_GENERATED` | 그 버전을 만든 주체. `SYSTEM_GENERATED` = AI 없이 서버가 계산한 버전 (단골 가게 발주 제안, #423) |
| `suggestion.generation_context` | JSONB | 승인 **전** 제안을 만드는 동안의 진행 · 복구 정보 (작업 참조와 생성 요약) |
| `execution.runtime_context` | JSONB | 승인 **후** 외부 실행의 진행 · 복구 정보. 쿠폰 POS 반영(#227 · #393): `retryable`(`false` 면 다시 보내도 같은 결과인 실패 — 기간 만료 · 조건 변경). `checkCount` 는 예전 POS 등록 결과 확인 방식에서만 썼다. 쇼핑몰 주문서(`PURCHASE_CHECKOUT`, #408): `{ commands[{ commandId, type, issuedAt, expiresAt, command, dispatch(PENDING · ACCEPTED · REJECTED), sendAttempts, lastSentAt, resentBeforeExpiry, jobId, result, resultAt }], payment{ state(AWAITING · PAID · EXPIRED), finalCheck, finalCheckFailures, lastCheckedAt } }`. 토큰 원문은 넣지 않는다 |
| `execution.exec_status` | `WAITING_AUTH` (인증 대기) · `CHECKING` (외부 결과 확인 중) 포함 | 실행 상태. 쿠폰 POS 반영(`COUPON_CREATE`)의 `CHECKING` 은 **POS 플러그인이 받아 가기를 기다림**이다 (#393) |
| `execution.operation` | `PURCHASE_ORDER_SEND` · `PURCHASE_CHECKOUT` · `COUPON_CREATE` · `COUPON_UPDATE` | 지금 지원하는 실행 종류. `PURCHASE_CHECKOUT` = 쇼핑몰 주문서 한 번 (#408). 주문서는 승인이 여러 개라 `approval_id` 에 줄 번호가 가장 작은 줄의 승인(대표)을 두고 줄별 승인은 `request_body.items[].approvalId` 에 둔다 |

- 새 칸을 만들지 않고 기존 칸을 쓴다.

  | 담을 내용 | 쓸 칸 |
  |---|---|
  | 주 거래처 | `item.default_supplier_id` |
  | 최종 상품 · 수량 · 가격 · 배송 조건 | `suggestion.payload` |
  | 기본 거래처 확인 결과 · 대체 사유 · 후보 비교 | `suggestion.evidence` |
  | 승인 범위 | `approval.approved_scope` |
  | 실행 직전 조건 변경 | `execution.scope_check` |
  | 상품 코드 · URL · 포장 환산 | `purchase_order_item.product_ref` · `units_per_order` |
  | AI 추적 | `langsmith_trace_id` |

- **미결제면 `paid_amount` · `paid_at` 이 둘 다 NULL이어야 한다.** 지금 DB `CHECK` 는 둘 중 하나만 채운 경우를 막지 못한다. 그래서 서비스에서 검증하고, 새 마이그레이션으로 제약을 보완해야 한다.
- `suggestion.status` 에는 "생성 중" · "생성 실패" 코드가 없다. `payload` · `evidence` 는 NOT NULL이라 결과 전에는 행을 만들 수 없다. **생성 중 · 실패 상태는 `ai_job.status` 로 본다** ([AI 작업 기록](#ai-작업-기록-ai_job)). `PENDING`(검토 대기)을 "생성 중"으로 같이 쓰지 않는다. 쿠폰 제안의 보류(사전 점검 · 검증 실패)는 `NEEDS_FIX` 로 저장한다 — 결과가 있는 보류라 생성 실패와 다르고, 승인할 수 없다 (#151).
- `execution.approval_id` 는 필수다. 생성 작업을 넣으려고 가짜 승인을 만들지 않는다.
- `suggestion` · `execution` 에는 `lease_owner` · `lease_expires_at` 칸이 없다. 여러 워커 처리 · 장애 후 자동 인계를 만들 때만 따로 검토한다. 없는 칸을 있다고 가정하지 않는다. AI 작업 단위의 처리 기한은 `ai_job.expires_at` 이 맡는다 ([AI 작업 기록](#ai-작업-기록-ai_job)).
- `approval.suggestion_id`는 사장님의 쿠폰 수정·취소 최종 확인에 한해 null이다. 이때 approved_scope에 operation(COUPON_REVISE·COUPON_CANCEL)·대상 쿠폰·확인 조건을 남기며 가짜 AI 제안을 만들지 않는다.
- `coupon.creation_source`는 AI·OWNER, `management_status`는 ACTIVE·STOPPED·REPLACED다. parent_coupon_id·revision으로 변경 전 버전을 연결하며 stopped_at을 종료 시각으로 보존한다. parent_coupon_id는 유일하며 변경 체인을 분기시키지 않는다. request_fingerprint는 같은 수정 요청 본문의 SHA-256이다.
- `approval` 은 결정마다 한 행이다 (보류 뒤 승인이면 두 행). 승인일 때만 `approved_scope` 에 그 버전의 `payload` 사본을 둔다. Java: `Approval` · `ApprovalDecision` (#226)
- `execution` Java: `Execution` · `ExecutionOperation` · `ExecutionStatus` (`WAITING_AUTH` · `CHECKING` 포함). 쿠폰 POS 등록의 `idempotency_key` 는 `COUPON_CREATE:{업무 키}` 다 (승인한 업무당 하나, #226).
- 쿠폰 POS 반영 실행 (#227 · #393): `PENDING` → 잡을 때 `RUNNING`(`executed_at`) → 보내기 직전 확인을 통과하면 `CHECKING`(플러그인 대기, `error_msg` 에 안내) → 플러그인이 받아 가면 `SUCCEEDED`(`external_ref` = `NSG-{couponId}` · `resolved_at`). 막히거나 기다리는 사이 운영 기간이 끝나면 `FAILED`(`error_msg` · `resolved_at`). 재시도는 같은 행을 `PENDING` 으로 되돌린다 (같은 키).
  - **`scope_check` 는 보내기 직전에 꼭 남긴다**: `{ checkedAt, valid, issues: [{ code, menuId, message }] }` (승인 때와 같은 현재 조건 재검증, 자기 쿠폰은 뺀다). 조건을 읽을 수 없으면 `{ valid: false, reason: "UNREADABLE_CONDITION" }`. 기간 만료로 막히면 재검증 전이라 남지 않는다
  - 결과 반영은 행을 잠근 뒤 아직 `RUNNING` · `CHECKING` 일 때만 한다 (서버 여러 대 · 늦은 회차가 끝난 결과를 덮지 않게)

### 쿠폰 사용 장부

- `coupon_redemption`은 플러그인 `USE`를 기록하고 사용 현황을 읽는다. `integration_id` · `external_event_id` 유일 키는 동일 사건 재전송 기준이고, `original_coupon_redemption_id`는 취소/환불의 원 사용 기록이다. 사건 ID가 다른 반복 사용은 유일 키로 합쳐지지 않는다. 의미와 집계는 [쿠폰 업무 규칙](domain.md#쿠폰)을 따른다.
- nullable인 coupon_id(쿠폰 매칭 전) · sales_order_id(주문 연결 미확보) · order_amount를 0이나 임의의 참조로 채우지 않는다. 쿠폰의 매장 · POS 연동 · POS 코드와 기록의 범위를 함께 확인한다.
- 현재 사용 장부에는 수집 완료 범위나 실제/데모를 보증하는 칸 계약이 없다. 일반 판매의 동기화 시각을 쿠폰 장부의 완료 시각으로 사용하지 않는다. 스키마·기존 마이그레이션은 변경하지 않는다.
- 쿠폰 적용 예약 `coupon_apply_hold` (#393): 토스 POS 플러그인 `/apply` 가 사용 한도 1회분을 잡는 행. 잡힌 것 = `used_order_id` · `released_at` 이 비어 있고 `expires_at`(5분) 전. `/use` 가 `used_order_id` 를, `/release` 가 `released_at` 을 채운다 (둘 다 채울 수 없다). 한도를 볼 때는 쿠폰 행을 먼저 잠근다.

## AI 작업 기록 (`ai_job`)

AI 작업의 **기준 기록**은 Spring 업무 DB의 `ai_job` 표다. 칸은 [표 설계 설명](../pjt_source/store-agent-db-desc.md#ai_job)에 있다.

**시작 · 기준**

- Spring이 작업을 시작할 때 행을 먼저 만들고, `ai_job_id` 를 Python에 `jobId` 로 넘긴다.
- Python의 보고 · 내부 호출에서 매장 · 사용자는 **이 행으로 정한다.** 요청 본문 · 경로의 `storeId` 를 쓰지 않는다.
- 진행 중(`PENDING` · `RUNNING` · `WAITING_AUTH`)인 작업은 조건부 유일 인덱스로 겹치지 않게 막는다.
  - 발주 실행(`PURCHASE_EXECUTE`): **매장당 하나** ([아키텍처 배포 범위](architecture.md#배포-범위): 매장당 실행기 변경 명령 1개).
  - 나머지 제안 · 분석: **같은 매장 · `job_type` · `workflow_key` 마다 하나.** 다른 메뉴의 레시피 초안처럼 업무가 다르면 동시에 진행한다.
- `workflow_key` 는 같은 대상이면 같은 값이 되게 만든다 (예: 레시피 초안은 메뉴 기준). 작업 ID처럼 요청마다 달라지는 값을 넣지 않는다. 그래야 버튼을 두 번 눌러도 작업이 두 개 생기지 않는다. 형식은 `{작업}:{대상}:{번호}` 이고 64자 안이어야 한다 (Python 도 1 ~ 64자만 받는다). 레시피 초안은 `recipe-draft:menu:{menuId}` (#82). 이름처럼 길이가 정해지지 않은 값은 넣지 않는다.
- 같은 업무가 이미 진행 중이면 새 작업을 만들지 않고 **진행 중인 작업을 그대로 돌려준다.** 화면은 그 작업의 진행 상황을 보여 준다. 동시에 들어온 요청은 유일 인덱스가 하나만 남기므로, 행 저장이 유일 인덱스에 막히면 진행 중인 행을 다시 조회해 돌려준다.
- 발주 실행만 예외로, **다른** 발주(`workflow_key` 가 다름)의 실행이 진행 중이면 409로 거절하고 앞 발주가 끝난 뒤 다시 요청하도록 안내한다. 다른 발주의 작업을 돌려주지 않는다.
- 화면은 이 표만 본다. Python 작업 등록부 · 체크포인트를 화면이 직접 보지 않는다.

**보고**

- 보고 순번은 `last_report_seq` 와 비교한다. 같으면 중복이라 무시하고(응답 유실 후 재시도), 작으면 순서가 뒤바뀐 것이라 거절하고, 크면 반영한다.
- 같은 순번 검사가 먼저다. 끝난 작업이라도 마지막 보고와 순번이 같으면 중복으로 보고 그대로 돌려준다 (`applied=false`).
- **끝난 작업(`SUCCEEDED` · `FAILED` · `CANCELED` · `SUPERSEDED`)에 온 새 순번 보고는 모두 거절한다.** 늦게 온 보고가 끝난 작업을 되살리지 않게 한다.
- 제안을 만드는 작업(레시피 초안 · 신메뉴 추천 · 발주 제안 · 쿠폰 제안)은 제안을 저장하기 전에 `SUCCEEDED` 로 끝낼 수 없다 (409). 화면에 "완료"인데 결과가 없는 상태를 막는다.
- 분석 작업(`OPERATIONS_ANALYSIS`)은 제안 대신 `ai_job.result` 에 결과를 저장한다. 결과를 저장하기 전에는 `SUCCEEDED` 로 끝낼 수 없다 (409, #247). 안의 모양은 `request_params.scope` 별로 정한다 (매출 `SALES`: [계약](../../contracts/sales-analysis/README.md), 홈 `HOME`: [계약](../../contracts/home-analysis/README.md)). 결과는 한 번만 저장하고, 같은 작업이 다시 보내면 처음 값을 돌려준다.
  - 매출의 단계별 작업은 기존 JSONB `request_params`에 검증한 `stage`·`actionTypes`·`diagnosisJobId`를 저장한다. 원인 진단의 기간 키와 운영 제안의 기준 진단 버전·주제 키는 [매출 분석 계약](../../contracts/sales-analysis/README.md#흐름)을 따른다. 기준 진단 번호는 매 요청의 새 작업 번호가 아니라 제안이 참조하는 완료 진단 버전이다.
- 보고 반영과 만료 처리는 조건부로 갱신한다 (`WHERE status IN (진행 중) AND last_report_seq < :seq`). 스케줄러와 늦은 보고가 동시에 와도 한쪽만 반영된다.
- 작업에 이미 `suggestion_id` 가 있으면, 같은 작업의 제안 저장 요청은 새 버전을 만들지 않고 기존 제안을 돌려준다 (응답 유실 후 재시도로 제안이 두 번 생기는 것을 막는다).
- `suggestion_id` · `execution_id` 를 연결할 때 그 행의 `store_id` 가 `ai_job.store_id` 와 같은지 서비스에서 확인한다. DB FK는 매장까지 확인하지 않는다.
- 제안 버전은 **같은 매장 · `workflow_key` 마다** 1부터 센다 (`UNIQUE (store_id, workflow_key, version)`). 작업 종류가 달라도 같은 제안 유형이면 같은 키로 동시에 저장할 수 있으므로, 최신 버전을 읽기 전에 `(store_id, workflow_key)` 단위로 잠근다 (트랜잭션 advisory lock).

**기한 (`expires_at`)**

- Spring은 작업을 만들 때 `expires_at` 을 작업 종류별 제한 시간으로 채우고, 보고가 오면 연장한다.
- 보고로 `WAITING_AUTH` 가 되면 `expires_at` 을 인증 대기 기한으로 다시 정한다. 대기 중에는 보고가 오지 않기 때문이다.
- 기한이 지난 작업은 스케줄러(`AgentJobExpireJob`, 1분마다, #113)가 정리한다. Python 장애로 `RUNNING` 에 멈춰 있지 않게 한다. 규칙은 [도메인 규칙 AI 작업 · 제안 조회](domain.md#ai-작업--제안-조회) 9.
  - 제안 · 분석 작업: `FAILED`(`error_code` `TIMED_OUT`)로 끝낸다.
  - 주문서 AI 작업(`PURCHASE_EXECUTE`)도 같이 `FAILED` · `TIMED_OUT` 으로 닫는다 (#408). 실행기 · AI 는 결제하지 않아 주문이 나갔을 수 있는 경우가 없고, 주문서 결과는 실행기 보고가 기준이다 ([도메인 규칙 주문 대기 · 주문서](domain.md#온라인-쇼핑몰-주문-대기--주문서)). 실행기 결과가 먼저 오면 Spring 이 작업을 닫는다.

## AI 작업 저장소 (`ai` 스키마)

Python 작업 등록부와 LangGraph 체크포인트는 업무 표와 **스키마 · DB 계정을 나눠** 둔다. 초기에는 같은 PostgreSQL 인스턴스를 쓴다.

| 표 | 담는 것 | 만드는 곳 |
|---|---|---|
| `ai.job` | 워커가 받아 가는 작업. PK는 Spring `ai_job_id`. 상태 · 선점 워커 · 기한 · 시도 횟수 · 취소 요청 | `ai/app/db/migrations/*.sql` |
| `ai.job_report` | Spring에 보낼 진행 · 결과 보고 편지함. 작업마다 `seq` 순번 | 같은 곳 |
| `ai.registry_migration` | 위 SQL 파일 적용 기록 | `ai/app/db/migrate.py` |
| `ai.checkpoints` 등 | LangGraph 체크포인트 (`thread_id` = `jobId`, [단계별 매출 진단](../../contracts/sales-analysis/README.md#단계별-워커-호환성)은 `sales-staged/1:{jobId}`) | `PostgresSaver.setup()` (버전은 `ai/requirements.txt`) |

- 칸은 `ai/app/db/migrations/` 의 SQL 파일에 있다. 이미 적용된 파일은 고치지 않고, 바꿀 내용은 다음 번호 파일로 만든다.
- 계정 · `ai` 스키마(소유자 = Python 계정) · 권한은 인프라 DB 초기화 스크립트 [`infra/ai-db/init.sh`](../../infra/ai-db/init.sh)가 만든다. 비밀번호는 환경변수(`AI_DB_PASSWORD`)로만 넘기고 SQL · 명령줄 · 서버 로그에 남기지 않는다. Flyway는 `ai` 스키마를 다루지 않는다.

  | 환경 | 실행 | 관리자 계정 |
  |---|---|---|
  | local | `bash infra/ai-db/init.sh local` 또는 compose `ai-db-init` | compose의 postgres 계정 |
  | dev | `infra/dev/update.sh` 때마다 compose `ai-db-init` | `nansogong/dev`의 `DB_USER` (`CREATEROLE` 필요) |
  | prod | 배포 때마다 `infra/ai-db/init.sh aws` (CodeDeploy `start.sh`) | RDS 마스터 계정 (`nansogong/prod/db`) |
- 표 생성 · 업그레이드는 배포 명령 `python -m app.db.migrate` 가 한다. 서버 · 워커는 실행 중에 표를 만들지 않는다. prod는 앱 서버마다 배포 때 실행하고, 같은 때 실행돼도 잠금(advisory lock)으로 한 번만 적용된다.
- Python 계정에는 업무 표 쓰기 권한을 주지 않는다. 업무 데이터는 Spring 내부 API로만 바꾼다.
- 반대로 Spring 계정도 `ai` 스키마를 쓰지 않는다. 관리자 계정(dev `DB_USER` · prod RDS 마스터)은 Spring도 쓰므로, 초기화 스크립트가 주는 Python 계정 멤버십은 `INHERIT FALSE, SET TRUE`(스키마 소유자 지정용)로만 준다.
- 등록부 API 상태는 Spring `ai_job`과 같다 (`PENDING` · `RUNNING` · `SUCCEEDED` · `FAILED` · `CANCELED`). 내부 저장은 단계별 매출 대기열에 `PENDING_SALES_V1`·`RUNNING_SALES_V1`을 사용하고 API에서 PENDING/RUNNING으로 바꾼다. 이전 워커의 선점·회수 조건에는 단계별 작업이 보이지 않는다. `0002-isolate-staged-sales-queue.sql`을 새 API·워커 시작 전에 적용한다. 기준 기록은 `ai_job`이며 화면·Spring은 등록부를 직접 보지 않는다.
- 같은 `jobId` 는 한 번만 접수한다. 같은 내용으로 다시 오면 기존 작업을 돌려주고, 내용이 다르면 거절한다.
- 선점은 `FOR UPDATE SKIP LOCKED` 로 한다. 처리 · 보고 · 끝내기는 그 워커가 기한(`lease_expires_at`) 안에 잡고 있을 때만 반영한다. 기한이 지나면 다른 워커가 회수해서 체크포인트에서 이어 간다. 시도 한도를 넘으면 `RETRY_EXHAUSTED` 로 끝낸다.
- 보고는 편지함에 먼저 쓰고, 작업마다 `seq` 순서대로 보낸다. 전송에 실패하면 남겨 두었다가 다시 보낸다. 작업을 끝낼 때는 마지막 보고를 같은 트랜잭션에서 넣는다.
- 실행기 명령 기록 표는 아직 설계 전이다 (#462). 칸 이름을 추측해서 만들지 않는다.

## 운영 비용 · 월별 확인

- `expense`는 기존 표를 사용한다. `V202611302100__add_expense_management.sql`은 생성 재시도용 `request_key VARCHAR(100)` · `request_hash VARCHAR(64)`와 처리 이력 `duplicate_of_expense_id BIGINT` · `replaces_expense_id BIGINT`를 추가한다. 두 이력 칸은 같은 매장 비용만 연결하도록 service에서 확인한다.
- `(store_id, request_key)`는 유일하다. 기존/데모 행은 두 요청 칸이 모두 NULL이다. 요청 지문은 SHA-256이며 키가 있으면 지문도 있어야 한다. source · 요청 지문은 최초 생성 때 고정한다. duplicate_of_expense_id가 있으면 EXCLUDED이고 자기 자신을 가리킬 수 없다. 기존 bank_transaction_id 유일 제약은 유지한다.
- 새 표 `expense_confirmation`은 `expense_confirmation_id`, `store_id`, `month DATE`, `category`, `status`, `confirmed_by`, `confirmed_at TIMESTAMPTZ`를 둔다. month는 기준월 첫날이며 `(store_id, month, category)`가 유일하다. 모든 월은 Asia/Seoul 기준이다.
- category는 RENT · PAYROLL · FEE · UTILITY · OTHER다. status는 UNCONFIRMED · CONFIRMED · NOT_APPLICABLE이다. UNCONFIRMED는 확인자 · 시각 모두 NULL, 나머지는 둘 다 필수다. 행 없음도 미확인으로 응답한다. 비용 변경에 따른 확인 해제는 해당 월 · 분류 행을 제거한다.
- 생성 · 편집 · 연결 · 확인은 비용 매장 잠금 안에서 수행한다. 업무 조건은 [운영 비용 규칙](domain.md#운영-비용-등록--확인), 공개 응답은 [비용 API](backend.md#운영-비용-등록--관리)를 따른다.
- 데모 확인은 `infra/demo-data/75_expense_confirmation.sql`이 제공한다. office는 5개 분류, campus는 월세·인건비만 확인하고 home은 미확인이다. 기존 데모 초기화가 FK 트리거를 끄므로 먼저 실행되는 `00_expense_confirmation_reset.sql`에서 데모 매장 확인 행만 정리한다.

## 주간 매출 분석 · 회원 수신 모드

- `agent_analysis_setting.mode`는 `VARCHAR(30) NOT NULL DEFAULT 'BALANCED'`다. BALANCED·SALES_FOCUSED만 허용한다 (`V202612071400`). 기존 설정은 BALANCED로 유지한다. 회원×매장 유일 제약과 disabled_categories 배열은 바꾸지 않는다.
- 주간 회차를 별도 표에 중복 저장하지 않는다. 기존 `ai_job`의 매장·작업 종류·COMBINED 기간 키·상태·완료 시각·작업 수가 재시도와 성공 재사용의 기준이다. 작업 키 잠금 안에서 성공·진행·총 3회 한도·30분 간격을 확인한 뒤 생성한다. AI 접수는 생성 트랜잭션이 끝난 뒤 수행한다.
- 주간 알림 번호는 결과 작업 번호를 사용한다. 읽음·지움은 서버 공용 결과나 회원 수신 설정에 섞지 않고 브라우저에서 회원·매장별로 저장한다.
