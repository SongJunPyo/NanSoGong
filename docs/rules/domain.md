# 도메인 규칙

도메인 구분, 도메인끼리 지킬 약속, 업무별 규칙, 지금 만들지 않는 기능을 모은 문서입니다. 사용자 흐름은 [유저 플로우 1.05](../pjt_source/유저_플로우_1.05.md)가 기준입니다. 기능 요구사항 번호(구현-x-y)는 `docs/pjt_source/요구사항정의서_수정본1.1.xlsx` 를 봅니다.

- 표 · 칸 · 타입은 [DB 규칙](db.md)에 있습니다.
- AI가 이 규칙을 어떤 흐름으로 수행하는지는 [AI 규칙](ai.md)에 있습니다.

## 도메인 목록

도메인은 패키지가 아니라 **클래스 이름 접두사**로 나눕니다 ([AGENTS.md 명명 규칙](../../AGENTS.md#3-명명-규칙)).

| 도메인 | 클래스 접두사 | URL | 유저 플로우 | 요구사항 |
|---|---|---|---|---|
| 회원 · 인증 | `Auth…`, `Member…` | `/api/auth/**`, `/api/me` | UF-01, 02 | 구현-1-1, 1-3, 1-4, 1-5, 7-1, 7-2 |
| 매장 | `Store…` | `/api/stores/**` | UF-01, 02 | 구현-1-2, 1-6 |
| 연동 | `Integration…`, `Pos…` | `/api/stores/{storeId}/integrations/**`, `/api/webhooks/tossplace` | UF-03, 04 | 구현-1-7 ~ 1-12, 1-14 |
| 날씨 | `Weather…` | `/api/stores/{storeId}/weather` | UF-02, 05 | 구현-1-13 |
| 홈 | `Home…` | `/api/stores/{storeId}/home/**` | UF-05, 06 | 구현-2-1 ~ 2-5 |
| 쿠폰 | `Coupon…`, `PosPluginCoupon…` | `/api/stores/{storeId}/coupons/**`, `/api/pos-plugin/coupons/**` (토스 POS 플러그인, #393) | UF-07, 08 | 구현-2-6 ~ 2-8, 5-6 |
| 매출 · 비용 | `Sales…`, `Expense…` | `/api/stores/{storeId}/sales/**` | UF-17, 18 | 구현-5-1 ~ 5-5 |
| 메뉴 · 레시피 | `Menu…`, `Recipe…` | `/api/stores/{storeId}/menus/**` | UF-15, 16 | 구현-4-1 ~ 4-5 |
| 품목 · 재고 | `Inventory…` | `/api/stores/{storeId}/inventory-items/**` | UF-09 ~ 11 | 구현-3-1 ~ 3-8 |
| 발주 · 입고 | `Purchase…` | `/api/stores/{storeId}/purchase-orders/**`, `/api/stores/{storeId}/suppliers/**`, `/executor/**`(실행기 전용) | UF-12 ~ 14 | 구현-3-9 ~ 3-14 |
| 에이전트 · 승인 | `Agent…`, `Approval…` | `/api/stores/{storeId}/agent/**` | UF-06, 19, 20 | 구현-6-1 ~ 6-9 |

## 도메인 경계

- 다른 도메인의 repository · Entity를 직접 쓰지 않는다. **그 도메인의 service 메서드(아래 계약)만 부른다.**
- 필요한 메서드가 없으면 다른 도메인 코드를 고치지 않는다. 그 도메인 라벨을 붙인 GitHub Issue로 요청한다 ([이슈 규칙](issue.md)).
- 계약을 바꾸려면 제공하는 도메인과 쓰는 도메인이 모두 확인해야 한다. 바꾼 뒤에는 이 문서와 [DB 규칙](db.md)을 같은 PR에서 고친다.
- `common/` · `frontend/src/api/client.js` 같은 공용 파일은 [AGENTS.md 작업 원칙](../../AGENTS.md#2-작업-원칙)을 따른다.

## 도메인 사이 메서드 계약

| 제공 도메인 | 메서드 | 입력 → 출력 |
|---|---|---|
| 매장 | `StoreService.checkOwner(memberId, storeId)` | 내 매장이 아니면 403 |
| 연동 | `IntegrationService.financialOrigin(storeId)` | 저장 금융 출처 → `IntegrationFinancialOriginResponse`. 호출자가 소유권을 확인한다. 모든 금융 연동의 명시적 `financeData` 메타데이터가 유효한 DEMO일 때만 DEMO이며, 누락·혼합·빈 목록은 `STORED_UNVERIFIED`다. 실제 은행 수집 완료나 현재 잔액을 보증하지 않는다 |
| 매장 | `StoreService.analysisOwners()` | 주간 매출 분석용 전체 매장 번호 → 소유회원 번호 `Map<Long, Long>` (#545). 서버 내부 전용이며 이름·주소·사업자번호를 반환하지 않는다. 에이전트는 그 회원으로 매장 권한을 확인하고 맥락을 조회한다 |
| 매장 | `StoreService.closedDaysByStore()` | 수요예측 스케줄러용 전체 매장 번호 → 정기 휴무 요일 `Map<Long, List<String>>` (#268). `store.closed_days`에서 null 요소만 제외하고 저장된 값을 그대로 준다. null · 빈 목록 · null 요소뿐인 목록은 빈 목록, 매장이 없으면 빈 Map이다. 회원 번호 · `checkOwner` 없이 서버 내부에서만 호출하며 외부 요청의 매장 권한은 호출자가 확인한다. 반환 Map · 목록은 변경할 수 없다 |
| 쿠폰 | `CouponSuggestService.context(memberId, storeId)` · `validate(memberId, storeId, CouponConditionRequest)` | 쿠폰 제안 맥락 · 조건 검증 (#150). 에이전트(`AgentJobService`)가 작업 행의 매장 · 요청자로 부른다. 메뉴 목록 · 원가는 `MenuService.getMenus` · `MenuCostService.getCosts`(요청자 권한 확인 포함, 한 번에), 판매는 `SalesSummaryService.sumByPosMenu` + `MenuService.resolveBaseMenus`, 시간대별 · 요일별 판매는 `SalesSummaryService.sumByHour` · `sumByWeekday` 로, 재고 충돌은 메뉴 1개당 재료 사용량 `RecipeService.baseUsageByMenu` · 재료 재고 상태 `InventoryStockService.activeStockSummaries`(따로 여는 읽기 전용 `REPEATABLE_READ` 트랜잭션)로 읽는다. 요일별 비교는 받은 날 수로 나눈 하루 평균 주문 수(소수 둘째 자리 반올림)로 한다 |
| 매장 | `StoreService.hasBizRegNo(storeId, bizRegNo)` · `findStoreIdByBizRegNo(bizRegNo)` | 토스 가맹점 주인 확인 · 앱 설치 웹훅 자동 연결 (#353). 이 매장의 사업자번호가 맞는지 → `boolean`, 사업자번호(숫자 10자리)가 같은 매장 번호 → `Optional<Long>` (사업자번호는 매장 전체 UNIQUE). 사업자번호를 밖으로 내보내지 않으려고 비교 결과 · 매장 번호만 준다. 회원 권한(`checkOwner`)은 확인하지 않는다: 연결 API 는 부르는 쪽이 먼저 확인하고, 웹훅은 요청자가 없다 |
| 매장 | `StoreService.getCouponSettings(storeId)` · `replaceCouponSettings(storeId, Map)` | 쿠폰 운영 설정 원본 JSON(`store.coupon_settings`)을 읽기 · 통째로 바꾸기 (#149). 저장한 적이 없으면 빈 값. 매장 권한 · 구조 검증은 부르는 쪽(쿠폰)이 한다 |
| 홈 | `HomeReadService.overview(memberId, storeId)` | 권한 확인 후 한국 날짜의 매장명 · 오늘 매출/지난주 같은 요일 비교 · 날씨 → `HomeOverviewResponse`. 출처별 실패와 미수신을 보존한다 ([홈 통합 조회](backend.md#홈-통합-조회)) |
| 홈 | `HomeReadService.briefing(memberId, storeId, inventoryPage, inventorySize, receivingPage, receivingSize)` | 재고 확인 대상 · 미입고 발주를 독립된 페이지로 조회하고 서버 사실 요약 → `HomeBriefingResponse`. `NO_THRESHOLD`만인 품목은 조치 대상에서 제외한다. `aiAnalysis` 는 에이전트 쪽 `AgentHomeAnalysisService.view`(저장된 AI 결과 · 진행 · 실패 · 오래됨), `suggestions` 는 `AgentSuggestionService.list`(결정 대기 `PENDING` · `NEEDS_FIX` 최대 5개)로 채운다 ([홈 AI 운영 분석](#홈-ai-운영-분석-165)). AI 생성 · 작업 시작 · 제안 저장 · 외부 실행은 하지 않는다
| 홈 | `HomeReadService.calendar(memberId, storeId, year, month, radiusMeters, page, size)` | 공휴일 · 행사 · 미입고 발주 예정일의 월별 캘린더 → `HomeCalendarResponse`. 출처별 실패 · 목업 · 수집 시각 · 누락을 보존한다 |
| 홈 | `HomeAnalysisContextService.context(memberId, storeId, businessDate)` · `dataAsOf(memberId, storeId, businessDate)` | 홈 AI 운영 분석 맥락 `HomeAnalysisContextResponse` (#165). 에이전트가 작업 행의 요청자 · 매장 · 기준 날짜로 부른다. 오늘 매출 · 지난주 같은 요일 비교(`SalesSummaryService.getSummary`) · 재고 확인 대상 수와 상위 10개(`InventoryStockService.getStockSummaries`) · 미입고 발주 수와 최근 10개(`PurchaseOrderService.getOrders`) · 날씨(`WeatherService.get`) · 7일 안 공휴일(`HomeHolidayService.get`)만 골라 담는다. 원천을 읽지 못하면 그 칸을 `null` 로 두고 `missing`(`HomeAnalysisMissing`)에 코드를 넣는다 (403 은 감추지 않는다). 외부 호출이 있어 트랜잭션을 열지 않는다. `dataAsOf` = 매출 쪽 `SalesAnalysisContextService.dataAsOf`(오늘 · 지난주 같은 요일) · 사용 중 품목의 마지막 장부 변동 · 기준점 시각 · 미입고 발주의 생성 · 주문 시각 · 매장 발주 · 발주 줄의 마지막 변경 시각(`PurchaseOrderService.lastChangedAt`, 취소 · 줄 정리 포함, #369) 중 가장 늦은 값(한국 offset). `context` 는 숫자보다 먼저 읽고, 자료가 없으면 읽은 시각. `dataAsOf` 메서드는 자료가 없으면 `null`. 재고 운영 기준 · 날씨 · 공휴일은 반영하지 못한다
| 날씨 | `WeatherWeeklyService.get(memberId, storeId)` | 매장 권한 확인 후 한국 오늘 포함 7일의 단기·중기예보 → `WeatherWeeklyResponse`. 시간별 예보의 실제 시각과 중기 오후 구간의 대표 시각·광역 구역·목업 여부·날짜별 미확보를 구분한다 ([날씨 API](backend.md#매장-날씨-조회)) |
| 날씨 | `WeatherService.get(memberId, storeId)` | 매장 권한 확인 후 저장된 주소 기준 `WeatherResponse`. 예보 · 목업 여부 · 발표/예보/수집 시각을 보존하고 외부 호출 중 DB 트랜잭션을 유지하지 않는다. 홈은 [날씨 조회](backend.md#매장-날씨-조회)의 오류·미설정을 해당 칸의 미확보로 처리한다 |
| 비용 | `ExpenseService.getPeriod(memberId, storeId, from, to)` | 매장 권한 확인 후 APPLIED 비용 원본과 조회에 걸친 월별 확인/미확인 목록 → `ExpensePeriodResponse`. 출금일과 비용 적용 기간을 구분하며 원가율·예상 이익은 계산하지 않는다 |
| 매출 | `SalesService.saveOrders(storeId, integrationId, List<PosOrder>)` | POS 주문 저장 → `SalesSaveResult`. 맨 앞에서 `checkPosIntegration` 이 실패하면 400, 아무것도 저장하지 않는다. 결과는 새로 저장 · 취소 반영 · 변화 없음 수, 실패한 주문번호. 같은 (`integration_id`, `external_order_id`) 가 다시 오면 새로 저장하지 않고 늘어난 취소 수량만 반영한다 ([판매 → 재고 차감](#판매--재고-차감) 12 ~ 15). 새로 저장할 때 연결 행이 없는 POS 코드는 `addUnmappedIfAbsent` 로 미연결 행을 추가한다 |
| 매출 | `SalesService.ordersNeedingPayments(integrationId, externalOrderIds)` · `savePayment(integrationId, PosPayment)` | 연동 수집용 결제 재조회 주문 ID 목록과 결제 한 건 저장 (#449). 결제 기록 없음 · 취소 주문에 승인 결제 남음 · 완료 주문이면 재조회한다. 완료 주문은 같은 금액으로 결제 수단만 바뀌어도 합계로 알 수 없어 다시 묻는다. 저장된 주문에만 결제를 upsert하며 먼저 온 결제 웹훅은 건너뛴다. 연동 번호는 호출자가 확인한 값이다 |
| 매출 | `SalesService.getItemForDeduct(salesOrderItemId)` | 차감할 판매 항목 → `SalesDeductTarget` (매장 · 연동 · POS 코드 · 옵션 · 수량 · 취소 수량 · 판매 시각). 없으면 404. **부르는 쪽 트랜잭션 안에서만** 부를 수 있고(밖이면 `IllegalTransactionStateException`), 그 트랜잭션이 끝날 때까지 주문 행을 잠근다 |
| 매출 | `SalesService.markDeductStatus(salesOrderItemId, status, processingError)` | 차감 결과(`DONE` · `NEEDS_FIX` · `SKIPPED`)를 부르는 쪽 트랜잭션에 함께 기록한다 (트랜잭션 밖이면 `IllegalTransactionStateException`). 단독으로 불려도 주문 행을 먼저 잠근 뒤 상태를 읽어서, 동시에 와도 `DONE` 이후 전환은 거부된다. 바뀐 칸만 저장한다 ([판매 → 재고 차감](#판매--재고-차감) 10 · 17) |
| 매출 | `SalesService.findItemIdsByDeductStatus(status, afterId, limit)` | 차감 상태별 판매 항목 번호 중 `afterId` 보다 큰 것을 번호 순으로 `limit` 개 (차감 작업이 끝까지 넘겨 보는 용도, 잠그지 않음) |
| 매출 | `SalesService.findDeductedItemsWithCancel(updatedSince, afterId, limit)` | `DONE` 이고 취소가 있으며 그 뒤에 바뀐 항목 중 번호가 `afterId` 보다 큰 것 → `SalesCanceledItem` (번호 · 누적 취소 수량). 번호 순. 다음 페이지는 마지막 번호를 `afterId` 로 (처음은 0) |
| 매출 | `SalesSummaryService.sumByHour(storeId, from, to)` | 기간 판매를 한국 시간 0 ~ 23시별 `SalesHourSales`(시 · 주문 수 · 매출) 24줄로 (#150 쿠폰 제안 맥락, 매출 보기 `groupBy=HOUR` 와 같은 기준). 기간에 받은 날이 하나도 없으면 null. 매장 권한 · 기간 검사는 부르는 쪽이 한다 |
| 매출 | `SalesSummaryService.sumByWeekday(storeId, from, to)` | 기간 판매를 요일별 `SalesWeekdaySales`(요일 · 주문 수 · 매출 · 받은 날 수) 로 월 → 일 (#258 쿠폰 제안 맥락, 매출 보기와 같은 기준). 받은 날만 더하고, 받은 날이 없는 요일은 줄이 없다. 기간에 받은 날이 하나도 없으면 null. 매장 권한 · 기간 검사는 부르는 쪽이 한다 |
| 매출 | `SalesSummaryService.sumByPosMenu(storeId, from, to)` | 기간 판매를 (POS 연동, POS 메뉴 코드)별로 → `SalesMenuSales` (판매량 Σ(수량 − 취소 수량) · 매출(반올림 전, [매출 집계](#매출-집계) 1) · 마지막 POS 이름) + 받은 범위 · 기간 중 받은 날 수 (#116 메뉴 분석. #100 수요예측 입력은 하루씩 불러 날마다 받았는지 · 판매량을 본다). 옵션은 줄 안이라 따로 세지 않는다. 매장 권한 · 기간 검사는 부르는 쪽이 한다 |
| 매출 | `SalesSummaryService.orderTypeMix(storeId, from, to)` | 재고 운영 기준용 메뉴별 · 매장 전체 순판매 수량을 매장·포장/배달·유형 미상으로 묶은 `MenuOrderTypeMix`. 판매 줄의 주문 유형이 있으면 우선하고 없으면 주문 유형을 쓴다. 메뉴 미연결 줄도 매장 전체에 포함한다. 권한 · 기간 검사는 부르는 쪽이 한다 |
| 매출 | `SalesSummaryService.firstSoldByPosMenu(storeId)` | (POS 연동, POS 메뉴 코드)별 첫 판매 영업일 → `SalesMenuFirstSale` 목록 (#311 메뉴 분석의 출시 직후 제외). 모두 취소된 줄(수량 = 취소 수량)은 판매로 보지 않는다. 판매가 있는 코드만 나온다. 매장 권한 검사는 부르는 쪽이 한다 |
| 매출 | `SalesSummaryService.getSummary(memberId, storeId, from, to, groupBy, compareFrom, compareTo)` | 매장 권한 · 조회/비교 기간(최대 366일) 검증 후 `SalesSummaryResponse`. `compareFrom` · `compareTo`는 함께 지정하거나 함께 생략한다. 미수신 `null` · 비교 결과 · 수집 범위 · 연동 상태를 보존하며 홈·쿠폰이 재집계하지 않는다. 쿠폰의 전후 비교는 DAY로 각각 읽고 매장 전체 관측임을 안내한다. 읽기 전용 트랜잭션이다 |
| 매출 · 비용 | `SalesSummaryService.getHomeSummary(memberId, storeId, asOf)` | 홈 전용 오늘·전주 동시간 누적 `SalesSummaryResponse`. 홈이 서버에서 고정한 `Instant asOf`만 전달한다. 오늘 주문 마감은 asOf와 POS syncedUntil 중 이른 시각, 전주는 그 한국 시각의 7일 전이다. 오늘 동기화가 미확인이면 저장된 오늘 매출은 보존하고 comparison은 null이다. 취소 상태는 현재 asOf를 공유한다. 소유권 확인·REPEATABLE_READ·미수신/null·반올림은 기존 매출 기준이다. 일반 기간 조회를 변경하지 않는다 |
| 매출 | `SalesAnalysisContextService.context(memberId, storeId, from, to, compareFrom, compareTo)` · `dataAsOf(storeId, from, to, compareFrom, compareTo)` | 매출 AI 원인 분석 · 운영 제안 맥락 `SalesAnalysisContextResponse` (#247). 에이전트가 작업 행의 매장 · 요청자 · 기간으로 부른다 (홈 `HomeAnalysisContextService` 는 `dataAsOf` 만 부른다). `context` 는 매장 권한 · 기간 검사(`getSummary` 와 같은 규칙) 후 두 기간의 매출(`getSummary` DAY) · 요일별 하루 평균(`sumByWeekday`) · 원가 · 비용 · 예상 이익(`SalesProfitService.getProfit`, 비용 건별 내역 · 메모 제외)과 증감(매출 집계 8 규칙, 요일별은 반올림한 평균끼리, 원가율 · 이익률은 %p 차이, 비교 쪽 예상 이익이 음수면 증감률 `null`)을 한 트랜잭션(`REPEATABLE_READ`)에서 준다. 부족한 자료 `missing`: `SALES_NOT_RECEIVED` · `MATERIAL_COST_UNCONFIRMED` · `EXPENSE_UNCONFIRMED` 와 비교 기간의 `COMPARE_…` (받지 못한 날짜는 `period.notReceivedDates`). `dataAsOf` 는 맥락 숫자를 바꿀 수 있는 자료가 마지막으로 바뀐 시각(한국 offset)이다: 두 기간 판매 주문 · 줄 `updated_at`, 매장 비용 `updated_at`(기간 무관), 비용 확인 시각, 기간 끝까지 받지 못했으면 POS 마지막 동기화 시각. 자료가 하나도 없으면 `context` 는 읽은 시각, `dataAsOf` 메서드는 `null`(오래되지 않음으로 본다). 늘어난 취소의 재고 환원 · 비용 확인 되돌리기는 반영하지 못한다. `dataAsOf` 의 매장 권한 · 기간 검사는 부르는 쪽이 한다 |
| 연동 | `IntegrationService.checkPosIntegration(storeId, integrationId)` | 이 매장의 POS 연동(`TOSS_PLACE`)이 아니면(없음 · 다른 매장 · 다른 종류) 400. `status` 는 보지 않는다 (연결 해제 후 데이터 보존 범위 미정) |
| 연동 | `IntegrationService.getPosConnection(storeId, integrationId)` | 이 매장의 POS 연동 하나의 연결 상태 `IntegrationConnectionResponse` (상태 · 가맹점 ID 등, POS 메뉴 불러오기가 부른다). 확인은 `checkPosIntegration` 과 같아서 아니면 400. `status` 는 보지 않는다 (해제 여부는 부르는 쪽이 판단). 매장 권한은 부르는 쪽이 확인한다 |
| 연동 | `IntegrationService.getConnections(storeId, IntegrationProvider)` | 매장의 그 종류 연동들의 연결 상태 `List<IntegrationConnectionResponse>` (번호 · 종류 · 상태 · 마지막 동기화 시각, 번호 순). 없으면 빈 목록. 매장 권한은 부르는 쪽이 확인한다 |
| 연동 | `IntegrationService.salesCompleteThrough(storeId)` | 매장 판매 수집 완료일 → `Optional<LocalDate>` (한국 날짜, #296). 해제하지 않은 모든 POS의 완료일 중 가장 이른 날이다. 대상 없음 · 하나라도 미확인이면 empty. 매장 권한은 부르는 쪽이 확인한다 ([판매 수집 완료일](#판매-수집-완료일)) |
| 연동 | `IntegrationService.recordSalesCompleteThrough(storeId, integrationId, completeThrough)` | 모든 판매 페이지의 수신·저장 커밋을 확인한 수집기가 완료일을 기록한다 (#296). 같은 매장 POS만, 한국 날짜 어제까지. 연동 행을 잠그는 별도 트랜잭션으로 기록하며 같은 날·오래된 완료일은 건너뛴다. 다른 수집 상태와 마지막 동기화 시각은 바꾸지 않는다 ([판매 수집 완료일](#판매-수집-완료일)) |
| 연동 | `IntegrationService.posSalesCompleteThrough(storeId, integrationId)` | POS 연동 하나의 판매 수집 완료일 → `Optional<LocalDate>` (#352). 오늘·미래 날짜는 없는 것으로 본다. 토스 판매 수집이 다음 조회 시작점을 정할 때 쓴다. 다른 매장·없는 연동·POS가 아닌 연동은 400 |
| 연동 | `IntegrationCouponCollectionService.status(storeId, integrationId, from, to)` | 한국 날짜 양끝 포함 최대 366일의 `CouponCollectionStatus` (#239). 호출자가 매장 권한을 확인한다. 이 매장의 토스 POS 연동만 받는다. 플러그인 USE 지원 여부, 수신 장부 출처·건수·마지막 수신 시각을 제공한다. 취소·환불 수집 지원과 완료 범위는 아직 없으므로 `complete=false`, `receivedFrom`·`syncedUntil=null`이다. 쿠폰 장부는 쿠폰 도메인의 `CouponRedemptionObservationService.observe`로 읽는다 ([쿠폰](#쿠폰)) |
| 메뉴 | `MenuService.resolve(storeId, integrationId, posMenuCode, List<String> optionCodes)` | 그 POS 연동의 연결로 코드 → `menuId` 와 옵션별 `menuId` (못 찾으면 null) |
| 메뉴 | `MenuService.resolveBaseMenus(storeId, integrationId, Collection<String> posMenuCodes)` | 지금 **기본 메뉴 연결**로 POS 메뉴 코드 여러 개 → `Map<posMenuCode, menuId>` (쿼리 한 번, #99 수요예측 입력). 기본 메뉴 연결 = 옵션 코드 `""` · `MAPPED` · 연결된 메뉴가 이 매장의 기본 메뉴. 연결 안 됨 · 제외 · 옵션 연결 · 없는 코드는 빠진다 (옵션까지 세면 두 번 센다). 판매 중지 메뉴도 넣는다. 기간 집계는 판매에 저장된 `menu_id` 가 아니라 이 메서드로 지금 연결 기준으로 센다 ([매출 집계](#매출-집계) 와 같은 기준). 연동 확인은 부르는 쪽 (`checkPosIntegration`) |
| 메뉴 | `MenuService.forecastMenus(storeId)` | 수요예측 대상 기본 메뉴 `List<MenuForecastTarget>` (메뉴 번호 · 분류, 번호 순, #267 수요예측 스케줄러용). 옵션 · 삭제 · 판매 중지(`INACTIVE`) 는 빼고 품절(`SOLD_OUT`) 은 넣는다 — `RecipeService.baseUsageByMenu` 와 같은 범위다 (둘 다 `MenuRepository.findOperatingBaseMenus`, #274. 레시피 유무는 보지 않음). 분류를 넣지 않은 메뉴는 `null`. 메뉴가 없으면 빈 목록. 매장 권한은 부르는 쪽이 확인한다 |
| 메뉴 | `MenuService.findPosTargets(storeId, Collection<Long> menuIds)` | POS 메뉴 연결에 쓰는 앱 메뉴 정보 `Map<menuId, MenuPosTarget>` (이름 · 옵션이면 기본 메뉴 번호 · 지금 레시피 유무). 없거나 다른 매장 메뉴는 빠진다 |
| 메뉴 | `MenuService.findSimilarMenus(storeId, List<MenuSimilarQuery> queries, limit)` | 이름 여러 개의 비슷한 메뉴 후보를 쿼리 한 번으로 → `List<List<MenuPosCandidate>>` (queries 와 같은 순서, 이름마다 유사도 높은 순, 유사도 0 · 비활성 메뉴는 빠진다). `parentMenuId` 가 null 이면 기본 메뉴 중에서, 있으면 그 메뉴의 옵션 중에서 찾는다 |
| 연동 | `PosMenuMappingService.addUnmappedIfAbsent(storeId, integrationId, posMenuCode, posOptionCode, posName)` | 연결 행이 없으면 `UNMAPPED` 로 추가, 있으면 그대로 (동시에 불러도 하나). 코드가 100자를 넘으면 건너뛰고, 이름이 비었거나 100자를 넘으면 코드를 이름으로 쓴다. 부르는 쪽 트랜잭션에 묶인다 |
| 메뉴 | `RecipeService.usageOf(menuId, List<OptionQty> options, at)` | **메뉴 1개 기준** 품목별 사용량 `Map<itemId, BigDecimal>`. `ALL` 줄만 읽는다 |
| 메뉴 | `RecipeService.usageOf(menuId, List<OptionQty> options, SalesOrderType orderType, at)` | 위와 같고 판매 주문 유형의 전용 줄도 더한다 (#357): `DINE_IN` → `ALL` + 매장 줄, `TAKEOUT` · `DELIVERY` → `ALL` + 포장 · 배달 줄, `UNKNOWN` · `null` → `ALL` 줄만. 기본 · 옵션 레시피 모두 같은 규칙이다 |
| 메뉴 | `RecipeService.baseUsageByMenu(storeId, at)` | 매장 **기본 메뉴별 1개당** 품목 사용량 `Map<menuId, Map<itemId, BigDecimal>>` (메뉴 번호 순, #129). 메뉴마다 `usageOf(menuId, List.of(), at)` 를 부른 것과 같다: `at` 시점 레시피 · `applies_to = ALL` 행만 · 0 이 된 품목 빠짐. 옵션 메뉴 · 판매 중지(`INACTIVE`) · 삭제된 메뉴(`deleted_at`) · 기본 레시피가 없는 메뉴는 빠지고 품절(`SOLD_OUT`)은 들어간다 (대상은 `MenuService.forecastMenus` 와 같은 `MenuRepository.findOperatingBaseMenus`, #274). 쿼리는 메뉴 수와 관계없이 두 번. 매장 권한은 부르는 쪽이 확인한다 |
| 메뉴 | `MenuCostService.unitCostsAt(storeId, Collection<Long> itemIds, at)` | 품목별로 `at` 이하 가장 최근 관리 단위 단가 `Map<itemId, BigDecimal>`. 단가 기록이 없거나 다른 매장 품목은 빠진다. 미래부터 적용되는 단가는 쓰지 않는다 |
| 메뉴 | `MenuCostService.getCosts(memberId, storeId, Collection<Long> menuIds, at)` | 메뉴 번호 여러 개의 원가 `Map<menuId, MenuCostResponse>` (받은 순서, #337 쿠폰 제안용). 매장 권한은 한 번만 확인하고(남의 매장 403), 메뉴마다 `getCost` 와 같은 결과다. 없는 메뉴 · 다른 매장 메뉴는 404 대신 빠진다. 쿼리는 메뉴 수와 관계없이 메뉴 · 레시피 · 품목 · 단가 한 번씩이다 |
| 메뉴 | `MenuCostService.recordManualCost(storeId, itemId, unitCost, effectiveFrom)` | 직접 입력 단가(`MANUAL`) 한 줄을 `item_cost` 에 추가. 값이 비었거나 · 단가가 음수 · `DECIMAL(19,4)` 를 넘거나 · 이 매장 품목이 아니면 400, 같은 품목 · 같은 적용 시각이 이미 있으면 409 (동시에 저장해 DB 에서 겹쳐도 409) |
| 메뉴 | `MenuCostService.recordReceiptCosts(storeId, List<ReceiptCostLine> lines, at)` | 입고 단가(`RECEIPT_PRICE`)를 `item_cost` 에 추가 (줄: 품목 · 입고 품목 번호 · 관리 단위 단가 · 재고에 더한 양). 적용 시작 = `at`(입고 확정 시각). 같은 품목 줄은 양 가중 평균 한 줄(소수 넷째 자리 반올림, `ref_id` = 가장 작은 입고 품목 번호). 이미 기록한 입고 품목이 든 품목 묶음은 통째로 건너뛴다 (묶음의 다른 줄도 새로 기록하지 않음). 같은 품목 · 같은 시각 단가가 있으면 1마이크로초씩 뒤로 민다 (입고 단가가 쓰인다). 값이 비었거나 · 단가 음수 · `DECIMAL(19,4)` 초과 · 양 ≤ 0 · 이 매장 품목이 아니면 400 (아무것도 저장하지 않음). 품목 행을 먼저 잠그고(`InventoryItemService.lockSameStore`) 남긴 뒤, `item.unit_cost` 사본을 **이력의 최신값**으로 맞춘다 (`InventoryItemService.changeUnitCosts`. 확정 시각보다 나중 직접 입력 단가가 있으면 그 값). **부르는 쪽 트랜잭션 안에서만** ([발주 · 입고](#직접-발주--입고-확정) 12) |
| 재고 | `InventoryDeductService.deductForSale(salesOrderItemId)` | `resolve` → `usageOf`(판매 주문 유형 포함) × 판매 수량 → 장부 기록(이미 취소된 수량은 환원까지) → `deduct_status` 변경. `DONE` 이면 아무것도 하지 않는다 |
| 재고 | `InventoryDeductService.applyCancel(salesOrderItemId)` | `DONE` 인 판매의 늘어난 취소 수량만큼 환원 행 추가. 새로 썼으면 true |
| 재고 | `InventoryCostService.lastCostChangedAt(storeId, Collection<Long> salesOrderItemIds)` | 판매 항목들의 판매 차감(`SALE`) · 취소 환원(`CANCEL`) 장부 중 가장 늦은 생성 시각(`created_at`) → `Instant` (#289, 매출 AI 분석의 자료 변경 판단용). 발생 시각(`occurred_at`)이 과거인 지연 반영도 잡는다. 빈 목록 · 해당 매장 장부 없음은 `null`. 다른 매장 · 다른 유형은 제외한다. 중복 번호를 제거하고 1,000개씩 나눠 조회한다. 읽기만 하며 매장 권한은 부르는 쪽이 확인한다 |
| 재고 | `InventoryCostService.saleCosts(storeId, List<InventorySaleCostQuery>)` | 판매 항목별 재료 원가 (#146, 원가율 · 예상 이익용) → `Map<salesOrderItemId, InventorySaleCost>` (`cost` · `status`). 입력은 `DONE` 인 판매의 번호 · 판매 수량 · 지금 누적 취소 수량. 이 매장 장부의 판매 차감 · 취소 환원 행으로 위에서부터 판정한다: ① 판매 차감 행 없음 → 전부 취소된 판매면 `CONFIRMED` 0, 아니면 결과에서 뺀다 ② 수량이 0 이 아닌 판매 차감 행에 단가 없음 → `NO_UNIT_COST` ③ 누적 취소 > 장부에 환원한 누적 취소(가장 큰 `CANCEL:{id}:{n}`) → `CANCEL_PENDING` ④ 그 밖 → `CONFIRMED`, 원가 = −Σ(`qty_delta` × `unit_cost`) 반올림 전. ②③ 은 원가 null. 개수 제한 없이 받고 1,000개씩 나눠 조회한다. 읽기만 한다 |
| 재고 | `InventoryStockService.recordReceipt(storeId, itemId, receiptItemId, qty, unitCost, occurredAt)` | 입고 확정 트랜잭션 안에서 장부에 `RECEIPT` +qty(관리 단위)와 관리 단위 단가 `unitCost`(없으면 null)를 기록 → `InventoryTransactionResponse`. 키 `RECEIPT:{receiptItemId}`, 같은 키면 처음 기록을 돌려준다. qty ≤ 0 · 소수 넷째 자리 이상 · 단가 음수 · `DECIMAL(19,4)` 초과 · 다른 매장 품목이면 400. 사용 중지 · 초기 재고 없는 품목도 받는다. **부르는 쪽 트랜잭션 안에서만** (밖이면 `IllegalTransactionStateException`) ([발주 · 입고](#직접-발주--입고-확정)) |
| 재고 | `InventoryStockService.getStockSummaries(memberId, storeId, name, active, statuses, pageable)` | 매장 권한 확인 후 필터에 맞는 `Page<InventoryStockSummaryResponse>`. 추정 재고 · 기준점 · 최근 변동 시각은 기존 재고 계산을 따른다. `REPEATABLE_READ` 읽기 전용 트랜잭션에서 계산하고 필터 뒤 페이지를 자른다. 홈은 확인 대상을 우선순위로 정렬하려고 전체 필터 결과를 서버 안에서 받아 최종 페이지를 자른다 |
| 재고 | `InventoryItemService.validateSameStore(storeId, Collection<Long> itemIds)` | 품목이 하나라도 없거나 다른 매장 것이면 400. 사용 중지 여부는 보지 않는다 |
| 재고 | `InventoryItemService.lockSameStore(storeId, Collection<Long> itemIds)` | `validateSameStore` 와 같지만 품목 행을 트랜잭션 끝까지 잠근다 (id 순). 단가 이력을 남기고 사본을 맞추는 동안 다른 단가 저장이 끼어들지 못하게 한다 (지금은 `recordReceiptCosts` 만 부른다). **부르는 쪽 트랜잭션 안에서만** |
| 재고 | `InventoryItemService.changeUnitCosts(storeId, Map<Long, BigDecimal> unitCosts)` | 단가 이력의 최신값으로 현재 단가 사본(`item.unit_cost`)을 맞춘다 (지금은 `recordReceiptCosts` 만 부른다). 이 매장 품목만 바꾼다. **부르는 쪽 트랜잭션 안에서만** |
| 재고 | `InventoryItemService.getItemsByIds(storeId, Collection<Long> itemIds)` | `Map<itemId, InventoryItemResponse>` (이름 · 단위 등). 없거나 다른 매장 품목은 빠진다 |
| 재고 | `InventoryStockService.currentStocks(storeId, Collection<Long> itemIds)` | 품목별 지금 추정 재고(관리 단위) `Map<itemId, BigDecimal>`. 재고 현황 목록의 `estimatedQty` 와 같은 값이다. 기준점(초기 재고 · 실사)이 없는 품목 · 없거나 다른 매장 품목은 빠진다 (0으로 채우지 않는다). 장부가 실제보다 많이 빠졌으면 음수일 수 있다(`CHECK_NEEDED`). 사용 중지 품목도 기준점이 있으면 준다. 품목 수와 관계없이 쿼리 하나라 부르는 쪽 트랜잭션 격리 수준과 관계없이 한 시점의 수량이다. 매장 권한은 부르는 쪽이 확인한다 |
| 재고 | `InventoryStockService.activeStockSummaries(storeId)` | 사용 중 품목의 재고 현황 줄 `List<InventoryStockSummaryResponse>` (추정 재고 · 입고 예정 · 상태 · 발주 검토 기준 · 목표 확보 수량 · 포장 규격). 재고 현황 목록과 같은 계산, 이름 순. 매장 권한은 부르는 쪽이 확인한다 (#142 · #222) |
| 재고 | `InventoryItemService.countByDefaultSupplier(storeId, supplierId)` | 그 거래처를 주 거래처로 둔 품목 수 `long` (사용 중지 품목 포함). 거래처 삭제가 쓰이는지 확인할 때 부른다 (#567). 매장 권한은 부르는 쪽이 확인한다 |
| 재고 | `InventoryItemService.defaultSupplierIdsOf(storeId, Collection<Long> itemIds)` | 품목별 주 거래처 번호 `Map<itemId, supplierId>`. 주 거래처가 없는 품목 · 없거나 다른 매장 품목은 빠진다 (#222) |
| 재고 | `InventoryItemService.purchaseConfigsOf(storeId, Collection<Long> itemIds)` | 품목별 구매 설정 `Map<itemId, InventoryPurchaseConfig>` (#305 발주 제안). 설정이 없는 품목 · 없거나 다른 매장 품목은 빠진다. 매장 권한은 부르는 쪽이 확인한다 |
| 발주 | `PurchaseSupplierService.getSuppliersByIds(storeId, Collection<Long> supplierIds)` | 거래처 정보 `Map<supplierId, PurchaseSupplierResponse>` (이름 · 출처 · 주문 방식 · 연락처 · 배송 기간). 없거나 다른 매장 거래처 · null id 는 빠진다. 매장 권한은 부르는 쪽이 확인한다 (#189) |
| 발주 | `PurchaseSupplierService.leadTimeDaysOf(storeId, Collection<Long> supplierIds)` | 거래처별 배송 기간(주문부터 도착까지 기본 일수) `Map<supplierId, Integer>`. 없거나 다른 매장 거래처 · 값이 비었거나 음수인 거래처는 빠진다 (0일로 보지 않는다). 매장 권한은 부르는 쪽이 확인한다 |
| 발주 | `PurchaseSupplierService.leadTimesOf(storeId, Collection<Long> supplierIds)` | 거래처별 배송 기간과 출처 `Map<supplierId, PurchaseLeadTime(days, source, orderCount)>` (재고 운영 기준용). 거래처에 넣은 값(`MANUAL`)이 먼저고, 없으면 최근 10건 발주의 주문일 → 그 발주 첫 입고 도착일 일수(한국 날짜)의 중앙값(`RECEIPTS`, 가운데가 둘이면 올림). 아직 입고가 없거나 도착이 주문보다 이른 발주는 세지 않는다. 둘 다 없거나 다른 매장 거래처는 빠진다 (기본값은 부르는 쪽이 정한다). 매장 권한은 부르는 쪽이 확인한다 |
| 재고 | `InventoryPolicyService.refreshAfterCommit(storeId)` | 그 매장 재고 운영 기준을 지금 트랜잭션 커밋 뒤 다시 계산한다 (따로 커밋, 실패해도 부르는 쪽 저장은 그대로, 자동 계산이 꺼져 있으면 안 함). 거래처 배송 기간을 바꾸면 발주 쪽이, 기본 메뉴 레시피를 저장하면 메뉴 쪽(`RecipeService`)이 부른다 |
| 발주 | `PurchaseOrderService.incomingQtyOf(storeId, Collection<Long> itemIds)` | 품목별 입고 예정(관리 단위) `Map<itemId, BigDecimal>`. 계산은 [발주 필요량](#발주-필요량) 2. 입고 예정이 없거나 다른 매장 품목은 빠진다 (0으로 채우지 않는다). 부르는 쪽 트랜잭션 안에서 읽는다. 매장 권한은 부르는 쪽이 확인한다 (#222) |
| 발주 | `PurchaseOrderService.overdueIncomingQtyOf(storeId, Collection<Long> itemIds)` | 입고 예정 가운데 발주의 도착 예정일이 오늘(한국 날짜)보다 앞인 양 `Map<itemId, BigDecimal>` (관리 단위). 도착 예정일이 없는 발주는 넣지 않는다. 그런 양이 없는 품목은 빠진다. 매장 권한은 부르는 쪽이 확인한다 (#222) |
| 발주 | `PurchaseNeedService.needsOf(storeId, Collection<Long> itemIds)` | 고른 품목의 발주 필요량 `List<PurchaseNeedResponse>` (발주 제안 맥락용). 상태와 관계없이 계산한다 (여유면 필요량 0). 사용 중지 · 없거나 다른 매장 품목 · null id 는 빠진다. 이름 순. 매장 권한은 부르는 쪽이 확인한다 (#222) |
| 발주 | `PurchasePlanService.context(storeId, supplierId, itemIds)` · `lookup(jobId, storeId, supplierId, PurchaseLookupRequest)` · `validate(jobId, storeId, supplierId, itemIds, PurchasePlanRequest)` · `checkSuggestion(jobId, storeId, supplierId, itemIds, payload)` | 발주 제안 맥락 · 상품 확인 · 계획 검증 · 저장 전 확인 (#305 · #463). 에이전트(`AgentJobService` · 제안 저장)가 작업 행의 매장 · `request_params`(`supplierId` = 주 거래처 · `itemIds` = 품목 하나)로 부른다. 규칙은 [발주 제안](#발주-제안). `checkSuggestion` 은 다시 검증해 실패하거나 후보 금액이 다르면 400 (부르는 쪽 트랜잭션에 묶인다). 통과하면 **저장할 payload**(후보를 서버 계산 총액 순으로 놓고 후보 번호 `C1` · `C2` 를 붙인 것)를 돌려주고, 제안 저장은 그 payload 로 저장한다. 이 클래스는 에이전트 service 를 부르지 않는다 (순환 방지) |
| 발주 | `PurchaseOrderService.lastUnitPricesOf(storeId, supplierId, Collection<Long> itemIds)` | 같은 거래처에서 품목마다 가장 최근 발주 줄의 관리 단위당 단가(`unit_price` ÷ `units_per_order`, 소수 넷째 자리 HALF_UP) `Map<itemId, BigDecimal>` (#305 가격 상승률 기준). 취소한 발주는 뺀다. 최근 = 주문 시각(없으면 만든 시각) → 줄 번호. 산 적이 없는 품목은 빠진다. 매장 권한은 부르는 쪽이 확인한다 |
| 발주 | `PurchaseOrderService.statusOf(storeId, purchaseOrderId)` · `applySendAccepted(storeId, purchaseOrderId, externalOrderRef, orderedAt, expectedArrival, rejectedReasons, now)` · `markSendUnknown` · `cancelUnsent(storeId, purchaseOrderId, reason, now)` · `markRequestedByOwner(storeId, purchaseOrderId, externalOrderRef, orderedAt)` | 승인 발주 보내기 결과 반영 (#408, `PurchaseOrderSendService` 가 실행 결과와 같은 트랜잭션에서 부른다). 지금 상태(없으면 404) · 접수(보내기 전 · 결과 불명 → `ACCEPTED`, 거절된 상품 코드의 줄 `REJECTED` · 나머지 `ACCEPTED`) · 결과 불명(`READY_TO_SEND` → `NEEDS_CHECK`) · 주문이 안 들어간 것이 확실할 때 취소(보내기 전 · 결과 불명 → `CANCELED`, 줄 닫음) · 사장님이 "주문됐어요"로 확인(`NEEDS_CHECK` → `REQUESTED`). 다른 상태면 바꾸지 않는다. 매장 권한은 부르는 쪽이 확인한다 |
| 발주 | `PurchaseOrderService.getOrders(memberId, storeId, statuses, pageable)` | 매장 권한 확인 후 `Page<PurchaseOrderSummaryResponse>`. 상태 필터가 비면 전체, 정렬은 `pageable`을 따른다. 읽기 전용 트랜잭션이다. 홈은 미입고·부분입고 상태만 읽고 `expectedArrival`을 실제 도착일로 단정하지 않는다 |
| 발주 | `PurchaseOrderService.lastChangedAt(storeId)` | 이 매장 전체 발주와 발주 줄의 `updated_at` 중 가장 늦은 값 → `Instant` (#412, 홈 AI 분석의 자료 변경 판단용). 취소 · 완료된 발주와 발주 상태가 유지되는 개별 줄 정리를 포함하며 생성 · 주문 시각이나 미입고 목록으로 제한하지 않는다. 발주가 없으면 `null`이다. 읽기 전용이며 매장 권한은 부르는 쪽이 확인한다 |
| 메뉴 | `MenuService.expectedDailySalesOf(storeId, Collection<Long> menuIds)` | 메뉴별 하루 예상 판매량 `Map<menuId, Integer>` (`menu.expected_daily_sales`, 신메뉴 등록 · 메뉴 수정에서 사장님이 넣는 값, 재고 부족 기준용). 값이 없는 메뉴 · 없거나 다른 매장 메뉴는 빠진다. 매장 권한은 부르는 쪽이 확인한다 |
| 메뉴 | `RecipeDraftService.context(memberId, storeId, draftMenuId)` | AI 레시피 초안 맥락 (#35 ①): 사용 중 품목과 현재 단가(확인되지 않으면 null), 기본 메뉴(옵션 · 판매 중지 제외)별 지금 레시피. `draftMenuId` 가 옵션 메뉴면 그 기본 메뉴와 지금 레시피를 `baseMenu` 로 준다 (#220, 판매 중지여도). 아니면 `baseMenu` 는 null. 에이전트는 레시피 초안 작업의 `request_params.menuId` 를 넘긴다 (신메뉴 추천은 null) |
| 메뉴 | `RecipeService.versionsOf(storeId, menuId, from, to)` · `versionOf(storeId, versionId)` | 구현-6-9가 제안과 실제 저장을 비교할 때 쓰는 레시피 저장 이력 (#414). 목록은 양끝 포함 저장 시각 범위의 `RecipeVersionSummaryResponse`(버전 번호 · 메뉴/옵션 번호 · 대상 유형 · 저장 시각 · 제안 번호), 저장 시각·번호 오름차순. 상세는 `RecipeVersionDetailResponse`(버전 번호 · 제안 번호 · 그때 저장한 품목/수량/주문 유형 줄, 빈 옵션 저장이면 빈 목록). 기간이 비었거나 `from > to` 면 400. 다른 매장·없는 메뉴/버전은 404. 호출자가 매장 접근 권한을 확인한다. 새 버전 배포가 끝나기 전 저장(마이그레이션 뒤 옛 서버가 받은 저장 포함)은 버전 목록에 없다. 이력은 배포 완료 시각 이후부터 믿는다 |
| 메뉴 | `MenuSearchTrendService.search(memberId, storeId, MenuSearchTrendRequest)` | 인증된 회원의 매장 권한을 확인하고 메뉴 후보 키워드의 상대 검색 관심도를 조회한다. 결과는 `MenuSearchTrendResponse`이며 원천·목업 여부·수집 시각·조회 기간을 포함한다. AI 제안 생성·메뉴 저장은 하지 않는다 |
| 에이전트 | `AgentJobStartService.start(storeId, memberId, jobType, workflowKey, requestParams, input)` | AI 작업 시작 (#82) → `Started(AgentJobResponse, created)`. 같은 매장 · 종류 · 업무 키로 진행 중인 작업이 있으면 새로 만들지 않고 그 작업(`created=false`). 작업 행을 먼저 커밋하고 트랜잭션 밖에서 Python `POST /jobs` 에 넘긴다. 접수가 안 되면 작업을 `FAILED`(`error_code`)로 닫고 503(다시 하면 될 수 있음) · 500(Python 이 거절). 그사이 보고가 왔으면 닫지 않고 그 작업을 돌려준다. **트랜잭션 밖에서** 부른다. 매장 권한 · 대상 확인은 부르는 쪽이 한다. 발주 실행(`PURCHASE_EXECUTE`)은 받지 않는다 |
| 에이전트 | `AgentJobStartService.findActive(storeId, jobType, workflowKey)` · `findRunning(storeId, jobType, workflowKey)` | 같은 매장 · 종류 · 업무 키로 진행 중인 작업 → `Optional<AgentJobResponse>`. `findActive` 는 시작 전 확인용으로 작업 행을 잠근다 (메뉴 개선 시작이 후보 검사보다 먼저 본다, #188). `findRunning` 은 화면 조회용으로 잠그지 않고, 기한이 지났는데 정리 전인 작업은 `FAILED` · `TIMED_OUT` 으로 보여 준다 (진행 중 작업 조회 API, #573 · #574). 매장 권한은 부르는 쪽이 확인한다. 발주 실행은 받지 않는다 |
| 에이전트 | `AgentSuggestionService.linkSaved(storeId, suggestionId, SuggestionType, workflowKey)` | 저장 결과에 제안을 연결한다 (#83 레시피 저장). 없거나 다른 매장 · 유형이 다름 · 업무 키가 다름이면 400. 최신 버전인지는 보지 않는다. 결정 전(`PENDING` · `ON_HOLD` · `NEEDS_FIX`) 버전이면 확인 완료(`ACKNOWLEDGED`)로 바꾸고, 다른 상태는 그대로 둔다. 업무 키를 잠근 뒤 읽는다. 부르는 쪽 트랜잭션 안에서만 (밖이면 `IllegalTransactionStateException`) |
| 메뉴 | `RecipeDraftService.checkNewMenuSuggestion(memberId, storeId, jobInput, payload)` | 신메뉴 추천 제안 저장 전 마지막 확인 (#133, 에이전트 제안 저장이 작업 입력 `request_params` 와 함께 부른다): 검증 실패 줄 · 새 재료 3개 이상 · 매장 품목 미사용 · 기존 기본 메뉴(판매 중지 · 삭제 포함)와 이름 같음(띄어쓰기 · 영문 대소문자 무시) · 작업 입력 `itemIds`(사장님이 고른 재료) 중 레시피에 없는 것이 있음(#480)이면 400 |
| 에이전트 | `AgentSuggestionService.saveOwnerEdit(storeId, baseSuggestionId, SuggestionType, title, summary, payload, evidence, changeReason)` | 사장님이 고친 내용을 새 버전(`OWNER_EDITED` · `PENDING`)으로 저장 (#194). 업무 키를 잠근 뒤 고친 버전이 최신 · 검토 대기 · 보완 필요 · 보류인지, 같은 업무에 승인 버전 · 진행 중 AI 작업이 없는지 확인한다 (아니면 409, 없는 제안 · 다른 매장 · 다른 유형은 404). 결정 전 버전은 대체됨. 매장 권한 · 내용 검증은 부르는 쪽이 한다. **부르는 쪽은 트랜잭션 밖에서** 부른다 (앞에서 읽은 제안이 같은 영속성 컨텍스트에 남지 않게) |
| 에이전트 | `AgentSuggestionService.findByWorkflow(storeId, workflowKey, SuggestionType)` | 같은 업무 키 · 유형의 제안 버전 전부 (최근 것부터). 신메뉴 추천 목록(#133)과 발주 신청(#463: 그 품목의 열린 추천안을 찾는다)이 부른다. 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentSuggestionService.checkRegenerable(storeId, suggestionId, SuggestionType)` | 재생성할 수 있는 제안인지 확인하고 그 업무 키를 돌려준다 (쿠폰 #195 · 발주 #400). 없거나 다른 매장 · 다른 유형 404, 최신 버전 · 검토 대기 · 보완 필요 · 보류가 아니면 409. 잠그지 않는다. 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `ApprovalService.lockForDecision(storeId, suggestionId, SuggestionType, ApprovalDecision)` | 업무 키를 잠근 뒤 결정할 수 있는지 확인 (#226) → `Decidable(suggestion, repeated)`. 같은 결정이 이미 끝났으면 `repeated` 에 그 결정. 최신 · 검토 대기 또는 보류가 아니면 409, 승인인데 같은 업무 키에 승인 버전이 있거나 AI 작업이 진행 중이면 409, 없는 제안 · 다른 매장 · 다른 유형은 404. **부르는 쪽 트랜잭션 안에서만**, 그 트랜잭션에서 제안을 처음 읽는 호출이어야 한다 |
| 에이전트 | `ApprovalService.claimCouponCreates(limit, now)` · `failStuckCouponCreates(startedBefore, limit, message, now)` · `failExpiredCouponCreateWaits(today, limit, message, now)` · `recordScopeCheck` · `succeedExecution` · `failExecution(id, message, now, retryable)` · `markExecutionChecking` · `couponCreateOf(storeId, couponId)` · `retryCouponCreate(storeId, couponId)` | 쿠폰 POS 반영 실행 (#227 · #393, 쿠폰 `CouponPosSyncService` 가 부른다) → `ApprovalExecution`(승인한 회원 `approvedBy` 포함). 확인할 실행을 잡아 `RUNNING`(SKIP LOCKED) · 오래된 `RUNNING` 은 재시도 가능한 `FAILED` 로 · 플러그인 대기(`CHECKING`) 중 운영 기간이 끝난 것은 재시도 불가 `FAILED` 로(둘 다 부르는 쪽 트랜잭션 안에서만) · 대조 결과 · 결과 반영(잠근 뒤 아직 `RUNNING` · `CHECKING` 일 때만, 반영했는지 `boolean`) · 조회 · 재시도(다시 해 볼 만한 `FAILED` → `PENDING`). 재시도는 부르는 쪽 트랜잭션 안에서만, 안 되면 409 |
| 쿠폰 | `CouponSuggestService.revalidateApproved(memberId, storeId, CouponConditionRequest, couponId)` | 승인한 쿠폰을 보내기 직전 재검증 (#227). `validate` 와 같은 계산에서 이 쿠폰 자신을 진행 쿠폰 · 예산 사용액에서 빼고 `PAST_PERIOD` · `STOCK_CONFLICT` 를 보지 않는다 (레시피 · 재고도 읽지 않는다) |
| 연동 | `IntegrationService.findPluginCaller(pluginKey)` | 토스 POS 플러그인(#393)이 보낸 키(`X-Plugin-Key`)의 SHA-256 으로 찾은 연결된(`CONNECTED`) 토스 연동 → `Optional<PosPluginCaller>`(매장 · 연동 · 가맹점 ID). 모르는 키 · 해제 · 오류 상태면 빈 값. `PosPluginKeyFilter` 가 부른다. 요청자가 없어 매장 권한 대신 이 키로 매장을 정한다 |
| 연동 | `IntegrationMallConnectService.sessionTokenFor(storeId, mallKey)` | 쇼핑몰 연결 토큰 원문과 만료 → `MallSessionToken` (#465). 연결한 적 없음 · 끊음은 409 `MALL_AUTH_REQUIRED`(`MallAuthRequiredException`, `expired()=false`), 만료 · Redis 값 없음은 행을 `EXPIRED` 로 바꾸고 409 `MALL_SESSION_EXPIRED`. 실행기 API(`PurchaseExecutorController`)가 명령 전용 토큰이 정한 매장 · 쇼핑몰로 부른다. 원문을 로그 · 다른 저장소에 넘기지 않는다 ([쇼핑몰 연결](#쇼핑몰-연결)) |
| 연동 | `IntegrationMallConnectService.markExpired(storeId, mallKey, sessionFetchedBefore)` | Redis 연결 토큰을 지우고 연결 중이면 `EXPIRED` (#465). 실행기가 쇼핑몰 로그인이 풀렸다고 보고하면(`NEEDS_AUTH`) 발주 실행(#408)이 그 명령의 발급 시각을 `sessionFetchedBefore` 로 넘겨 부른다. 그 뒤에 다시 연결한 연결(`connected_at` 이 더 늦음)은 그대로 둔다 (옛 명령의 보고가 새 연결을 만료시키지 않게) |
| 연동 | `IntegrationMallConnectService.connectionsOf(storeId)` | 제휴몰(`app.purchase.partner-malls`) 순서대로 연결 상태 `List<IntegrationMallConnectionResponse>` (`NOT_CONNECTED` · `CONNECTED` · `EXPIRED`) (#465). 발주 화면의 쇼핑몰 연결 안내용. 매장 권한은 부르는 쪽이 확인한다 |
| 발주 | `PurchaseCommandTokenService.issue(commandId, storeId, mallKey, commandType, executionId, commandExpiresAt)` · `verify(commandId, token)` · `markFinished(commandId)` · `isFinished(commandId)` · `revoke(token)` | 명령 전용 토큰 (#465, #457 결정 8). `issue` 는 원문을 돌려주고 Redis `purchase:command-token:{sha256}` 에 범위(+ 주문서 실행 번호 · 명령 만료)만 둔다 (TTL = 명령 만료 + 10분, #408). 한 명령의 토큰은 하나다: 같은 명령으로 다시 부르면 같은 원문을 돌려준다 (원문은 `purchase:command:{commandId}:secret` 암호문, AI 워커 · 재전송이 같은 토큰을 쓴다). "결과 받음"은 명령 키 `purchase:command:{commandId}:finished`(30분)에 둔다. 명령 종류는 쇼핑몰 로그인이 필요한 `LOOKUP_PRODUCT` · `SEARCH_PRODUCTS` · `LIST_ORDERS` · `CREATE_CHECKOUT` 만 받는다 (그 밖은 발급 `IllegalArgumentException`, 확인 빈 값). 발주 실행(#408)이 명령을 보낼 때 발급하고, 결과를 받으면 `markFinished` 로 표시한다. `verify` 는 `CommandTokenFilter` 가 `/executor/**` 에서 부른다 (다른 명령 · 만료 · 폐기면 빈 값) |
| 쿠폰 | `CouponPosSyncService.markPickedUp(storeId, integrationId, today, now)` | 플러그인이 쿠폰을 받아 감 (#393): 그 연동의 플러그인 대기 쿠폰을 보내기 직전 확인을 한 번 더 한 뒤 `SYNCED` · 실행 `SUCCEEDED` (막히면 보내기 직전 확인과 같은 실패). 다른 연동의 쿠폰은 건너뛴다. `CouponPosPluginService` 트랜잭션 안에서만 |
| 메뉴 | `MenuService.pricesOf(storeId, menuIds)` | 메뉴별 판매가 `Map<menuId, BigDecimal>` (#393 플러그인 쿠폰 정률 할인 기준). 가격 없음 · 삭제 · 없거나 다른 매장 메뉴는 빠진다. 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `ApprovalService.createPurchaseCheckout(storeId, approvalId, purchaseOrderId, idempotencyKey, requestBody)` · `latestPurchaseCheckout` · `purchaseCheckout(executionId)` · `purchaseCheckoutCount` · `purchaseCheckoutByCheckoutId` · `awaitingPurchaseCheckouts(storeId)` · `purchaseCheckoutsNeedingWork(now, limit)` · `updatePurchaseCheckout(executionId, change)` · `approvedScopeOf(storeId, approvalId)` | 쇼핑몰 주문서 실행 (#408, `PURCHASE_CHECKOUT`). 만들기는 부르는 쪽 트랜잭션(발주 잠금) 안에서만, 같은 키면 그 실행. `updatePurchaseCheckout` 은 실행 행을 잠근 뒤 지금 값을 보고 `CheckoutChange`(진행 정보 · 상태 · 주문서 · 외부 번호 · 안내)를 적용한다 |
| 에이전트 | `AgentJobStartService.startPurchaseExecute(storeId, memberId, executionId, commandId)` · `AgentJobService.closePurchaseExecute(storeId, commandId, succeeded, errorCode, now)` · `commandTokenFor(jobId, commandId)` | 주문서 AI 작업 (#408, [계약](../../contracts/purchase-execute/README.md)). 시작은 매장에 진행 중인 작업이 있으면 409, 접수 실패는 `start` 와 같다. 닫기는 실행기 결과가 왔을 때 진행 중이면. 토큰은 AI 워커 내부 API 가 부른다 |
| 발주 | `PurchaseOrderService.beginCheckout(storeId, purchaseOrderId, today)` · `reopenQueue(storeId, purchaseOrderId, reason, now)` · `closeExcludedLines(storeId, purchaseOrderId, lineIds, reason, now)` · `cancelCheckout(storeId, purchaseOrderId, reason, now)` · `markCheckoutPaid(storeId, purchaseOrderId, paidAmount, paidAt, orderNo, orderedAt)` · `getOrderUnchecked(storeId, purchaseOrderId)` | 쇼핑몰 주문서 발주 상태 (#408, [주문 대기 · 주문서](#온라인-쇼핑몰-주문-대기--주문서) 2 · 4 ~ 6). `getOrderUnchecked` 외에는 부르는 쪽 트랜잭션 안에서만. 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `ApprovalService.createPurchaseOrderExecution(storeId, approvalId, purchaseOrderId, idempotencyKey, requestBody)` | 발주 보내기 실행 요청(`PURCHASE_ORDER_SEND` · `PENDING`, 같은 키면 그 실행 번호, #408). `lockForDecision` 뒤 같은 트랜잭션에서만 |
| 에이전트 | `ApprovalService.claimPurchaseOrderSends(orderMethod, limit, now)` · `checkStuckPurchaseOrderSends(orderMethod, startedBefore, limit, message)` · `purchaseOrderSendsToCheck(orderMethod, checkedBefore, maxChecks, limit, now)` · `succeedExecution(id, externalRef, summary, now)` · `partiallySucceedExecution(id, externalRef, summary, now)` · `purchaseOrderSendOf(storeId, purchaseOrderId)` · `retryPurchaseOrderSend` · `recheckPurchaseOrderSend(storeId, purchaseOrderId, message)` · `closePurchaseOrderSend(storeId, purchaseOrderId, externalRef, message, now)` · `stopPurchaseOrderSend(storeId, purchaseOrderId, message, now)` | 발주 보내기 실행 (#408, 발주 `PurchaseOrderSendService` · `PurchaseOrderService` 가 부른다) → `ApprovalExecution`(`purchaseOrderId` · `resultSummary` 포함). 보낼 실행을 잡아 `RUNNING`(그 주문 방식 발주만, SKIP LOCKED) · 멈춘 `RUNNING` 은 **`CHECKING`** 으로(주문이 나갔을 수 있다, 부르는 쪽 트랜잭션 안에서만) · 확인할 `CHECKING` 을 잡아 조회 횟수 + 1 · 접수 · 일부 접수 반영(잠근 뒤 아직 `RUNNING` · `CHECKING` 일 때만) · 조회 · 다시 보내기(다시 해 볼 만한 `FAILED` → `PENDING`) · 다시 확인(`CHECKING` 조회 횟수 0 · 안내 = message) · 사장님이 결과를 정함(`CHECKING` → `MANUALLY_CLOSED`) · 발주 취소 때 멈춤(발주보다 먼저 부른다. `PENDING` · `FAILED` → 다시 보내지 않는 `FAILED` 이고 `true`, 보내는 중 · 확인 중은 409, 끝난 전송 · 실행 없음은 바꾸지 않고 `false`). 마지막 넷은 부르는 쪽 트랜잭션 안에서만, 실행을 처음부터 잠그며 읽는다(`lockLatestPurchaseOrderSend`), 실행 없음 404 · 상태가 다르면 409 |
| 에이전트 | `ApprovalService.record(storeId, suggestionId, memberId, ApprovalDecision, reason, approvedScope)` · `createCouponExecution(storeId, approvalId, couponId, idempotencyKey, requestBody)` | 결정 기록 · 제안 상태 변경 → `ApprovalRecord` (쿠폰 #226 · 발주 #400) / 쿠폰 POS 등록 실행 요청(`COUPON_CREATE` · `PENDING`, 같은 키면 그 실행 번호). 둘 다 `lockForDecision` 뒤 같은 트랜잭션에서만 |
| 에이전트 | `AgentSuggestionService.latestAiGenerated(storeId, SuggestionType)` | 그 유형에서 AI 작업이 새로 만든(`AI_GENERATED`, 상태 무관) 가장 최근 제안 `Optional<AgentSuggestionResponse>` (쿠폰 새 추천 업무 키). 재생성 · 직접 수정 버전은 보지 않는다. 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentSuggestionService.latestDecidedId(storeId, SuggestionType, workflowKeyPrefix)` | 업무 키가 그 앞부분으로 시작하는 제안 가운데 가장 최근에 결정된(승인 · 반려) 번호 `Optional<Long>` (#305 · #463 발주 제안: 품목별 업무 키). 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentJobService.purchaseItemIdsOf(jobId)` | 발주 제안 작업이 맡은 품목 번호 (`request_params.itemIds`, 끝난 작업도). 없거나 발주 제안 작업이 아니면 빈 목록. 매장 권한은 부르는 쪽이 확인한다. 지금 부르는 곳은 없다 (품목 단위 작업(#463)이라 진행 중 작업에 없는 품목 `JOB_IN_PROGRESS` 가 없어졌다) |
| 에이전트 | `AgentSuggestionService.list(memberId, storeId, types, statuses, pageable)` | 사장님 제안 목록 (#142) → `Page<AgentSuggestionResponse>`. 매장 권한 확인 후 긴급도 → 표시 순서 → 최근 순. 홈 브리핑이 결정 대기(`PENDING` · `NEEDS_FIX`) 5개를 읽는다
| 에이전트 | `AgentHomeAnalysisService.view(memberId, storeId)` | 홈 AI 운영 분석 조회 (#165) → `AgentHomeAnalysisResponse`. 매장 권한 확인 후 가장 최근 완료 결과 · 오늘 진행 중 · 오늘 실패 작업 · 오래됨(`DATE_PASSED` · `DATA_CHANGED`. 홈 쪽 `dataAsOf` 와 발주 · 쿠폰 · 메뉴 제안(결정 포함, 메뉴 개선 추천 제외)의 마지막 생성 · 변경 시각 중 늦은 값으로 본다, #369). 작업을 시작하지 않는다. 홈 브리핑의 `aiAnalysis` 가 부른다 ([홈 AI 운영 분석](#홈-ai-운영-분석-165))
| 메뉴 | `MenuImproveCheckService.checkSuggestion(storeId, jobMenuId, payload)` | 메뉴 개선 추천 제안 저장 전 마지막 확인 (#185, 에이전트 제안 저장이 부른다): 작업의 메뉴와 다름 · 개선 방향 없음 또는 1000자 초과 · 새 이름이 빈 글 · 100자 초과 · 지금 이름 또는 다른 기본 메뉴 이름과 같음이면 400 ([메뉴 개선 추천](#메뉴-개선-추천) 5). 메뉴 표만 읽는다 |
| 에이전트 | `AgentSuggestionService.findByWorkflow(storeId, workflowKey, SuggestionType)` | 같은 업무 키 · 유형의 제안 버전 전부 (최근 것부터). 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentSuggestionService.lockForMenuAdd(storeId, suggestionId, workflowKey, SuggestionType)` · `markMenuAdded(storeId, suggestionId, menuId)` | 메뉴 추가 전 업무 키 · 제안 행 잠금 · `added_menu_id` 기록 (#133). 부르는 쪽 트랜잭션 안에서만. 없거나 다른 매장 · 업무 키 · 유형이면 404, 이미 추가했으면 409 |
| 에이전트 | `AgentSuggestionService.saveStockAlert(storeId, itemId, SuggestionUrgency, title, summary, payload, evidence)` | 재고 부족 알림 저장 (#142, 서버 규칙). 업무 키 `STOCK_ALERT:{itemId}`. 결정 전 최신 알림과 긴급도가 같고 소진 예상일(`payload.expectedDepletionDate`)이 당겨지지 않았으면 새 버전을 만들지 않고 그 번호를 준다. 긴급도가 바뀌거나 소진 예상일이 앞당겨지거나 처음 생기면 새 버전 · 결정 전 이전 버전 `SUPERSEDED` (소진 예상일이 미뤄지거나 없어진 것은 새 버전 사유가 아니다). 부르는 쪽 트랜잭션에 묶인다 |
| 에이전트 | `AgentSuggestionService.expireStockAlert(storeId, itemId)` | 부족이 풀린 품목의 결정 전 알림을 `EXPIRED` 로 닫는다. 최신이 확인 · 반려한 알림이면 만료 버전을 하나 덧붙여 부족 구간을 닫는다. 닫은 수를 준다 |
| 에이전트 | `AgentSuggestionService.openStockAlertItemIds(storeId)` | 결정 전이거나 확인 · 반려한 재고 부족 알림이 걸린 품목 번호들. 업무 키가 `STOCK_ALERT:{itemId}` 가 아닌 알림은 뺀다 |
| 에이전트 | `AgentSuggestionService.decideStockAlert(storeId, suggestionId, decision)` | 재고 알림 확인(`ACKNOWLEDGED`) · 반려(`REJECTED`) (#404). 업무 키를 잠근 뒤 최신 · 결정 전(`PENDING` · `ON_HOLD`) 버전만. 같은 결정은 그대로, 없으면 404 · 최신 · 결정 전이 아니면 409 · 그 밖 결정 400. 승인 기록(`approval`)은 남기지 않는다. 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentSuggestionService.saveCountReminder(storeId, weekStart, title, summary, payload, evidence)` | 주간 재고 정비 알림 저장 (서버 규칙). 유형 `STOCK_ALERT` · 긴급도 `NORMAL` · 업무 키 `STOCK_COUNT:{월요일}`. 그 주 알림이 이미 있으면 만들지 않고 `false`. 새로 만들면 지난주들의 결정 전 정비 알림을 `EXPIRED` 로 닫는다. 부르는 쪽 트랜잭션에 묶인다 |
| 에이전트 | `AgentForecastService.dailyForecasts(storeId, Collection<Long> menuIds, from, to)` | 메뉴별 일 예측 (#126, 재고 운영 기준용) → `List<DailyForecast(menuId, targetDate, predictedQty, upperQty, modelVersion, dataAsOf)>` 메뉴 · 날짜 순. 버전은 설정 `app.forecast.model-version`. 날짜는 양 끝 포함. 예측이 없는 날 · 메뉴 · 다른 매장 메뉴는 빠진다 (0으로 채우지 않는다). `upperQty` 는 비어 있으면 null. (메뉴, 날짜)마다 `data_as_of` 가 가장 늦은 행 하나 (#100). 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentForecastInputService.recentSales(storeId, Collection<Long> menuIds, from, to)` | 메뉴별 from ~ to(한국 날짜) 판매 `Map<menuId, MenuRecentSales(firstSaleDay, soldBefore, maxDailyQty)>` (재고 부족 기준이 예측 없는 메뉴 몫을 채울 때). 예측 요청과 같은 방식(`SalesSummaryService.sumByPosMenu` 하루씩 + `MenuService.resolveBaseMenus`)으로 센다. 받지 못한 날은 건너뛴다. `soldBefore` = 기간 전에도 팔림(그때 `firstSaleDay` 는 null). 팔린 적 없는 메뉴는 빠진다. 날 수만큼 매출을 읽는다 (재고는 14일). 매장 권한은 부르는 쪽이 확인한다 |
| 에이전트 | `AgentForecastService.forecastsByStartDay(storeId, Collection<Long> menuIds, firstDay, lastDay)` | 시작일별 "그날 전에 만든" 예측 (#356, 재고 부족 기준의 예측 오차 표본 #327) → `Map<LocalDate, List<DailyForecast>>`. 시작일 d 마다 `data_as_of` 의 한국 날짜가 d 이하인 실행 중 가장 늦은 실행의 d ~ d + 13 예측. 그런 실행이 없는 d 는 키가 없다. 버전은 설정 `app.forecast.model-version`. 실행에 없는 메뉴 · 날은 빠진다 (0으로 채우지 않는다). 매장 권한은 부르는 쪽이 확인한다 |
| 메뉴 | `RecipeDraftService.validate(memberId, storeId, draftMenuId, RecipeDraftValidateRequest)` | AI 초안 검증 (#35 ②): 줄마다 품목 찾기 · 관리 단위로 변환 · 현재 단가. 결과는 요청과 같은 순서 · 개수, 문제는 `reason` 코드. 매장에 없는 재료는 `NEW_ITEM`(ok) 으로 통과. 단가가 없거나 새 재료가 있으면 `totalCost` 는 null. 저장하지 않는다 ([계약 예시](../../contracts/recipe-draft/README.md)). `draftMenuId` 가 옵션 메뉴면 옵션 모드다 (#220): 0 이 아니면 통과(빼는 양은 음수), 빼는 줄이 매장 품목이 아니면 `ITEM_NOT_FOUND`, 지금 기본 레시피와 더해 음수가 되는 줄은 `OVER_DEDUCTED`(레시피 저장의 음수 검사와 같은 계산, 초안 줄은 `ALL`) |

- 재고의 품목 메서드 · `recordReceipt` · `currentStocks` 는 부르는 쪽이 `checkOwner` 를 이미 했다고 보고 매장 권한을 다시 확인하지 않는다. 재고 쪽은 발주 표를 직접 읽지 않는다 (입고는 발주 쪽이 환산한 수량을 넘기고, 배송 기간은 `leadTimesOf`, 입고 예정은 `incomingQtyOf` 로 받는다).
- 판매 저장·재고 차감용 매출 메서드는 서버 안에서만 부른다 (`checkOwner` 없음). `saveOrders` 의 `storeId` · `integrationId` 는 수집 작업이 연동 정보로 정한 값이다. 재고 쪽은 판매 Entity · Repository 를 직접 쓰지 않고 `getItemForDeduct` · `markDeductStatus` · `findItemIdsByDeductStatus` · `findDeductedItemsWithCancel` 만 부른다.
- 단가 이력(`item_cost`)은 메뉴 쪽이 관리한다. 품목 등록 · 수정 API는 구매 단가가 바뀌었을 때만 같은 트랜잭션에서 `recordManualCost` 를 부르고, 현재 단가 사본(`item.unit_cost`)은 품목 쪽이 갱신한다. 입고 확정이 입고 단가(`RECEIPT_PRICE`)를 남기면 같은 트랜잭션에서 품목 행을 잠그고 사본을 이력의 최신값으로 맞춘다 (`lockSameStore` · `changeUnitCosts`). 확정이 늦게 끝나는 사이 더 나중 직접 입력 단가가 저장됐으면 사본은 그 값으로 남는다. 사본이 옛 값이면 품목 수정에서 그 값을 다시 넣었을 때 이력이 남지 않기 때문이다. 두 단가 메서드도 매장 권한은 부르는 쪽이 확인한다.
- POS 메뉴 연결(`pos_menu_mapping`)은 연동마다 따로 있다. 한 매장에 POS 연동이 둘이면 같은 코드가 연동마다 다른 메뉴일 수 있어서 `resolve` 에 판매를 받은 `integrationId` 를 넘긴다. 판매 저장은 맨 앞에서 `checkPosIntegration` 을 한 번 부르고, 판매 줄마다 다시 확인하지 않는다. 연결 행을 만들고 고치는 일은 [POS 메뉴 연결](#pos-메뉴-연결)이 맡고, 앱 메뉴는 `findPosTargets` · `findSimilarMenus` 로만 읽는다 (매장 권한은 POS 메뉴 연결이 확인한다).
- `RecipeDraftService` 를 내부 API(`/internal/ai-jobs/{jobId}/…`)에서 부를 때 `memberId` · `storeId` 는 `ai_job` 행에서 꺼낸다 (요청 본문 · 경로의 값을 쓰지 않는다).
- `saleCosts` 결과에 없는 항목(다른 매장 · 없는 항목 · 장부 없음)은 **부르는 쪽이 원가 미확인으로 본다.** 0원으로 더하지 않는다. 매장 권한도 부르는 쪽이 확인한다. `NO_UNIT_COST` 는 판매 시각 단가 사본([판매 → 재고 차감](#판매--재고-차감) 25)이 비어서 생기므로 지금 단가를 넣어도 풀리지 않는다. `CANCEL_PENDING` 은 취소 환원 작업(24)이 돌면 풀린다.
- `usageOf` 는 메뉴 1개 기준만 돌려준다. **수량을 곱하는 일은 `deductForSale` 이 맡는다.** 취소 · 부분 취소가 생겨도 `usageOf` 는 바꾸지 않는다.

## 판매 → 재고 차감

1. 옵션 `qty` 는 **잔당** 수량이다. 실제 옵션 수 = `quantity` × `qty` (아메리카노 2잔 + 샷 1 → 샷 2개).
2. 같은 메뉴 · 같은 옵션 조합 · 같은 줄 주문 유형이면 한 줄로 쓰고 `quantity` 를 늘린다. 옵션이나 줄 주문 유형이 다르면 다른 줄로 쓴다 (매장 1잔 + 포장 1잔 → 2줄).
3. 같은 옵션이 두 번 오면 하나로 합치고 `qty` 를 더한다 (샷 + 샷 → `qty: 2`). 코드가 같아도 가격이 다르면 합치지 않는다 (샷 500 + 무료 샷 0 → 옵션 2개).
4. `amount` = (`unit_price` + `option_price`) × `quantity` − `discount_amount`.
5. 차감 수량 = `quantity` − `canceled_quantity`.
6. 사용량 = Σ(기본 레시피 + 옵션 레시피 × `qty`) × 차감 수량. 단위는 품목의 관리 단위만 쓴다. 레시피는 판매 항목의 `order_type`(없으면 주문의 `order_type`)으로 고른다 (`usageOf(…, orderType, at)`, #358). 한 주문에 매장 · 포장이 섞여 주문 유형이 `UNKNOWN` 이어도 줄마다 자기 유형으로 차감한다: `DINE_IN` → `ALL` + 매장 줄, `TAKEOUT` · `DELIVERY` → `ALL` + 포장 · 배달 줄, `UNKNOWN` → `ALL` 줄만. 취소 환원은 판매 차감 행을 비율대로 되돌리므로(21) 포장재도 함께 환원된다. 바꾸기 전에 이미 `DONE` 인 판매는 다시 차감하지 않는다.
7. 메뉴나 옵션 코드가 매핑되지 않았으면 **차감하지 않고 `NEEDS_FIX`** 로 둔다. 매핑에서 '제외'로 정한 옵션(예: 얼음 적게)은 사용량 0으로 정상 처리한다.
8. 취소는 **기존 행을 고치지 않는다.** `canceled_quantity` 를 늘리고 재고 장부에 '취소 환원'을 추가한다.
9. 중복 방지 키는 판매 차감 `SALE:{orderItemId}`, 취소 환원 `CANCEL:{orderItemId}:{누적취소수량}` 이다. 다시 처리해도 한 번만 반영된다.
10. `deduct_status` 는 `PENDING` (저장만 함) → `DONE` (차감 완료) / `NEEDS_FIX` (미매핑 · 레시피 누락 → 연동 · 메뉴 화면에서 보완) / `SKIPPED` (재고를 쓰지 않는 메뉴) 로 바뀐다.
11. 같은 메뉴라도 **단가가 다르면 다른 줄**로 쓴다 (합치면 `amount` 가 틀어진다). 옵션 순서는 따지지 않는다. 합친 뒤 `line_no` 를 1부터 매긴다.
12. `saveOrders` 는 **주문마다 따로 커밋**한다. 실패한 주문만 되돌리고 `failedOrderIds` 로 돌려준다. 일시적인 실패(DB 연결 끊김 등)는 같은 주문을 다시 보내도 한 번만 저장되므로 그대로 재시도한다. 다시 보내도 매번 실패하거나 저장할 때 값이 바뀌는 값(100자 초과, 음수 금액, 음수 줄 금액, `DECIMAL(19,2)` 초과, 소수 셋째 자리 이하 금액)은 `PosOrder` 를 만들 때 `IllegalArgumentException` 으로 막는다. 끝의 0은 자릿수로 세지 않는다 (`4500.000` 통과, `4500.005` 거부: 반올림되면 재수신 때 같은 줄을 찾지 못한다). 옵션 가격은 음수(사이즈 다운 등)를 받는다.
13. 같은 (`integration_id`, `external_order_id`) 가 다시 오면 새 행을 만들지 않는다. 받은 줄을 메뉴 코드 · 단가 · 옵션 조합 · 줄 주문 유형으로 저장된 줄에 맞춰 (줄 유형 없이 저장된 줄은 유형을 빼고 맞춰) **`canceled_quantity` 가 늘어난 줄만** 반영한다. 같거나 줄어든 값, 저장된 줄과 맞지 않는 줄(메뉴 · 수량이 바뀜)은 반영하지 않는다. 하나라도 늘었으면 주문의 `status` · `canceled_at` · `source_updated_at` 을 새 값으로 바꾼다.
14. 다시 온 주문의 `source_updated_at` 이 저장된 값과 같거나 오래됐으면 반영하지 않는다. 어느 한쪽이라도 비어 있으면 13의 "늘어날 때만" 규칙만 적용한다.
15. 전체 취소도 **줄별 `canceled_quantity`** 로 받는다 (모든 줄 = `quantity`). 주문 `status` 만 보고 환원하지 않는다. 처음 받을 때 이미 취소된 수량은 그대로 저장한다 (차감할 때 바로 환원한다, 20).
16. `business_date` 는 `ordered_at` 의 한국 날짜(자정 기준)다. 영업 마감 시각 설정은 미정이다.
17. 차감 판정: 메뉴의 `resolve` 결과가 `EXCLUDED` 면 `SKIPPED`, `UNMAPPED` 면 `NEEDS_FIX`. `MAPPED` 인데 `usageOf` 결과가 비어 있으면 `NEEDS_FIX` (레시피 없음), 값에 음수가 있으면 `NEEDS_FIX`. `NEEDS_FIX` 에는 `processing_error` 사유를 남긴다. `DONE` 은 다른 상태로 바꾸지 않고, `PENDING` 으로 되돌리지 않는다.
18. 차감과 취소 반영은 **같은 주문 행을 잠가 차례로** 처리한다. 차감은 주문 행을 먼저 잠근 뒤 판매 항목을 읽는다 (먼저 읽으면 잠금을 기다리는 동안 옛 취소 수량이 남는다). 차감하는 동안 취소 수량이 바뀌지 않는다.
19. `refunded_amount` (주문 · 항목)는 **아직 채우지 않는다 (0).** 취소는 `canceled_quantity` 로 본다. 취소 · 환불 금액을 매출 집계에 어떻게 넣을지는 [#52](https://github.com/SongJunPyo/NanSoGong/issues/52) 에서 정한다. 데모 데이터(`infra/demo-data/50_sales.sql`)는 이 값을 채우므로, 데모와 실데이터의 집계가 다르게 나올 수 있다.
20. 장부 모양: 판매 차감(`SALE`)은 **판매 수량 전체**로 쓰고, 취소된 수량은 취소 환원(`CANCEL`) 행으로 쓴다. 차감할 때 이미 취소된 수량이 있으면 같은 트랜잭션에서 바로 환원 행을 쓴다. 그래서 어디까지 환원했는지는 가장 큰 `CANCEL:{id}:{누적취소수량}` 키로 안다 (없으면 0). 예) 라떼 3잔(우유 200ml) 중 1잔 취소 후 차감 → `SALE` −600, `CANCEL:{id}:1` +200.
21. 환원량 = 판매 차감량 × (지금 누적 취소 − 이미 환원한 누적 취소) / 판매 수량. 전부 취소되면 남은 양을 그대로 되돌려 합이 정확히 0 이 되게 한다. 환원 행은 되돌리는 판매 차감 행(`reversed_inventory_transaction_id`)과 그 행의 단가를 쓴다.
22. 발생 시각: 판매 차감은 `ordered_at`, 취소 환원은 주문의 `canceled_at` (없거나 판매 시각보다 이르거나 미래면 처리 시각).
23. 판매가 전부 취소된 뒤 처음 차감하면 장부 없이 `DONE` 이다.
24. 차감은 판매 저장과 따로 **1분마다 작업(`InventoryDeductJob`)** 이 한다: `PENDING` 을 오래된 것(번호 순)부터 200건 차감하고 (예외가 난 항목은 건너뛰고 그 뒤를 처리), `DONE` 중 최근 7일 안에 바뀐 취소 후보를 번호 순으로 200개씩 끝까지 넘겨 보며 아직 반영하지 않은 것을 환원한다 (한 회차 최대 200건, 남은 것은 다음 회차). 이미 반영한 후보가 앞에 많아도 뒤의 새 취소를 놓치지 않게 하려는 것이다. 작업은 `app.inventory.deduct-job-enabled` (기본 `true`) 로 끄고 켠다. `NEEDS_FIX` 는 1시간마다 번호 순으로 **끝까지** 다시 시도한다 (메뉴 연결 · 레시피를 고치면 그때 차감된다). 고치지 않은 항목이 앞에 많아도 다른 판매 · 다른 매장의 재시도가 밀리지 않게 하려는 것이다. 판매 항목마다 따로 커밋하고, 실패한 항목은 상태가 그대로라 다음 회차에 다시 한다.
25. 판매 차감의 단가(`unit_cost`)는 판매 시각(`ordered_at`)의 관리 단위 단가다 (`MenuCostService.unitCostsAt`). 단가 기록이 없는 품목은 비워 두고 차감은 그대로 한다. 취소 환원은 21 처럼 판매 차감 행의 단가를 쓴다.
26. 재고 장부를 생성하지 않는 선택 매출 데모 보충은 `NEEDS_FIX`·`processing_error=DEMO_SALES_ONLY`로 구분한다. 자동 차감·재시도 대상에서 제외하고 직접 차감 요청도 409로 막는다. 실제 차감 완료(`DONE`)나 재고 미사용(`SKIPPED`)으로 표시하지 않으며 원가는 미확인이다. 전체 데모 적재의 장부 생성 방식은 유지한다. 적재·기존 보충 상태 정정은 [데모 안내](../../infra/demo-data/README.md#12월-매출-데모-보충)를 따른다.
27. **주문 시각(`ordered_at`)이 지금보다 뒤인 판매는 차감하지 않는다** (#345). 상태는 `PENDING` 그대로 두고, 시각이 지난 뒤 회차에 한 번만 차감한다 (직접 차감 요청도 같다). 미래 시각 장부를 미리 쓰면 날이 지날 때마다 그날 몫이 빠져 재고가 계속 줄어 보이기 때문이다. 작업은 이런 항목을 200건 처리 개수에 세지 않고 뒤의 항목으로 넘어간다 (미래 판매가 앞에 쌓여도 뒤의 판매가 밀리지 않게). 회차마다 다시 확인하므로 주문 시각을 바로잡으면 다음 회차에 차감된다. 판매 저장에서 미래 주문을 막을지는 매출 쪽 범위다.

## 재고 계산

1. **추정 재고 = 가장 최근 기준점 수량 + 기준 시각 이후 장부 변동의 합.** 기준점은 `stock_count` 의 최신 행(`counted_at` 순, `INITIAL` 초기 또는 `COUNT` 실사), 변동은 `inventory_transaction.qty_delta` 다. 재고 수량을 칸 하나에 고쳐 쓰지 않고 매번 장부로 계산한다.
2. 시점은 **발생 시각(`occurred_at`)** 으로 판단한다. 반영 시각(`recorded_at`)으로 계산하지 않는다.
3. 기준 시각 **이후(초과)** 에 발생한 변동만 더한다. 기준 시각 이전이나 같은 시각에 발생한 변동은 늦게 들어와도 더하지 않는다. 기준 수량에 이미 포함된 것으로 본다.
4. 기준점이 없으면 추정 재고는 `null`(미설정)이다. 0으로 처리하지 않는다.
5. 계산 결과가 음수여도 0으로 자르지 않는다. 레시피 과다 · 입고 누락의 신호이므로 실사로 바로잡는다.
6. 추정 재고를 실사 수량처럼 보여 주지 않는다. 응답에 기준점 종류 · 기준 시각을 함께 준다.
7. 초기 재고(`INITIAL`)는 **품목당 한 번만** 입력한다. 다시 입력하면 409. 이후 수량 수정은 실사(`COUNT`)로 한다.
8. 초기 재고의 기준 일시는 미래일 수 없고(400), 사용 중지된 품목에는 입력할 수 없다(400).
9. 특정 시각의 추정 재고는 그 시각 이하의 가장 최근 기준점 + (기준 시각 초과 ~ 그 시각 이하) 변동으로 계산한다. 실사 · 폐기를 저장하기 전 미리보기에 쓴다.
10. 실사(`COUNT`)와 폐기 · 손실은 초기 재고가 있어야 등록한다. 없으면 400. 사용 중지 품목 · 미래 시각도 400.
11. 실사 · 폐기 · 손실의 시각은 **가장 최근 기준점보다 뒤**여야 한다. 그 이전 시기의 변동은 기준 수량에 이미 포함돼 계산에 들어가지 않기 때문이다. 이전 시각은 400, 기준점과 같은 시각의 실사는 중복으로 보고 409.
12. 실사를 저장할 때 그 시각의 추정 재고를 서버가 계산해 `estimated_qty` 에 남긴다. 차이 = `counted_qty` − `estimated_qty` (음수면 기록보다 덜 있었다).
13. 폐기 · 손실은 줄어든 양을 양수로 받아 장부에 음수 `qty_delta` 로 기록한다 (`DISPOSAL` · `LOSS`).
14. 폐기 · 손실의 중복 방지 키는 `ADJUST:{Idempotency-Key 헤더}` 다. 같은 키로 다시 보내면 새로 기록하지 않고 처음 기록을 돌려준다. 헤더가 없으면 서버가 키를 만들므로 중복을 막지 못한다.
15. 폐기 · 손실의 단가(`unit_cost`)는 발생 시각(`occurred_at`)의 관리 단위 단가 사본이다 (`MenuCostService.unitCostsAt`). 단가 기록이 없거나 첫 단가가 발생 시각보다 뒤면 비워 두고 기록은 그대로 한다. 같은 키 재요청은 처음 기록(그때 단가)을 돌려준다. 이미 비워 둔 행은 고치지 않는다 (장부는 추가만 한다).
16. 재고 현황의 품목 상태는 추정 재고와 발주 검토 기준(`item.reorder_point`)으로 정한다. 위에서부터 먼저 맞는 것을 고른다.

    | 조건 | 상태 |
    |---|---|
    | 초기 재고 없음 | `NOT_INITIALIZED` |
    | 추정 재고 < 0 | `CHECK_NEEDED` (기록 확인 필요, 실사 권장) |
    | 추정 재고 = 0 | `SHORTAGE` |
    | `reorder_point` 없음 (미산정) | `NO_THRESHOLD` |
    | 추정 재고 ≤ `reorder_point` | `SHORTAGE` |
    | 그 외 | `ENOUGH` |

17. 운영 기준(`reorder_point` 발주 검토 기준 · `target_qty` 목표 확보 수량 · `policy_basis` 근거)은 **서버가 매일 계산**한다 (구현-3-3, `InventoryPolicyService`). LLM 이 아니라 코드 계산이다. 사장님은 품목마다 발주 검토 기준을 직접 정하거나 여유 일수를 바꿀 수 있다 (18).
    - 언제: 사용 중 품목만 바꾸고, 매장마다 따로 커밋한다 (실패한 매장 · 품목은 마지막 기준 유지). 계산하는 동안 그 매장의 사용 중 품목 행을 잠근다 (설정 저장과 겹쳐도 직접 지정값을 덮어쓰지 않게). `app.inventory.policy-job-enabled=false` 면 아래 자동 계산을 모두 하지 않는다 (테스트는 끈다).

        | 때 | 대상 |
        |---|---|
        | 매일 04:30 (Asia/Seoul) · 서버가 켜질 때 (`InventoryPolicyJob`, 켜질 때는 재고 부족 알림보다 먼저) | 모든 매장 · 모든 사용 중 품목 |
        | 품목 등록 · 사용 중지 품목 다시 사용 · 주 거래처 변경(구매 설정 저장) · 거래처 배송 기간 변경 · 기본 메뉴 레시피 저장 · 자동 모드 여유 일수 · 하루 예상 사용량 변경 · 직접 지정에서 자동으로 전환이 **커밋된 직후** (`refreshAfterCommit`, 따로 커밋. 실패해도 저장은 그대로) | 그 매장 모든 사용 중 품목 |
        | 10분마다 재고 부족 알림 회차 앞 (`refreshUncalculated`) | 기준이 없고 다시 계산하면 바뀔 수 있는 품목만, 그 품목만 잠그고 DB 의 지금 값으로 계산한다: 산정 전 · `NO_USAGE` 인데 지금은 레시피가 쓰는 품목 · `NOT_ENOUGH_HISTORY` 인데 하루 예상 사용량이 있는 품목. 판매 일수 · 표본은 하루에 한 번 늘어 매일 회차가 맞춘다. 고를 품목이 없으면 잠그지도 과거 자료를 읽지도 않는다. 사유가 그대로면 근거를 바꾸지 않는다 |

      입고 확정으로 배송 기간 추정값이 바뀐 것 · 메뉴 판매 상태(판매 중지 ↔ 판매 중)를 바꾼 것은 다음 매일 회차에 반영된다.
    - **발주 검토 기준(부족 기준) 자동값** (`InventoryReorderPointCalculator`, #327). 기준일은 계산하는 날(한국 날짜)이다.

        ```text
        보호 기간 n   = 주 거래처 배송 기간 L (leadTimesOf) + 품목 여유 일수 B (item.reorder_buffer_days, 기본 1)
        L            = 거래처에 넣은 값 → 없으면 최근 입고 기록 중앙값 → 둘 다 없거나 주 거래처가 없으면 1일 (가정)
        예상 소모 E(n) = Σ 메뉴: n일 예측이 다 있으면 Σ 날 예측 × 1개 기본 사용량
                            하루라도 비면 (예측 없는 메뉴) 하루 판매 추정 × 1개 기본 사용량 × n × 1.5
                     하루 판매 추정 = 최근 14일 하루 최대 판매량 → 판매 없으면 메뉴 하루 예상 판매량(menu.expected_daily_sales)
                     둘 다 없는 메뉴가 하나라도 있으면 E(n) 없음 (근거 missingMenus)
        과거 표본 d   = 시작일 d 부터 n일: 실제 소모 A(재고 장부 판매 − 취소) · 그 기간 시작 전에 만든 예측의 예상 소모 F
        ① 예측 표본(F 가 있는 표본) 28개 이상 · E(n) 있음 → FORECAST_ERROR: E(n) + max(0, 95% 분위수(A − F))
        ② 아니면 실제 표본 28개 이상                       → ACTUAL_USAGE:   95% 분위수(A) + 채운 신메뉴 몫
        처음 시작하는 품목 (표본 28개 전)
        ③ 판매 기록 7일 이상                               → EARLY_MAX_USE:  지금까지 하루 최대 소모 × n
        ④ 아니면 하루 예상 사용량 U 있음 (item.expected_daily_use) → OWNER_ESTIMATE: U × n × 1.5
        ⑤ 모두 아니면 미산정 (reason NOT_ENOUGH_HISTORY)
        ```

      표본이 28개가 되면 ① · ② 로 저절로 바뀐다. 판매 기록 일수 = max(오늘 − 90일, 첫 판매 차감일) ~ 마지막 완료일 (판매 없는 날 포함, 근거 `salesDays`). 첫 판매 차감일은 전체 기간에서 찾는다 (창 앞에 팔린 적 있으면 창 안에서 뜸해도 처음 시작하는 품목이 아니다).
      배송 기간이 가정(1일)이면 근거 `leadTimeSource: DEFAULT`, 입고 기록이면 `RECEIPTS` · `leadTimeOrderCount`, 거래처 값이면 `MANUAL`. 화면 ⓘ 에 "가정" · "최근 입고 N번" 으로 보여 준다.

      예) 우유: 배송 2일 + 여유 1일 = 3일, 3일 예상 소모 24,000ml, 과거 오차 95% 분위수 1,800ml → 25,800ml
      - 사용량은 기본 메뉴의 `ALL` · 매장 · 포장/배달 레시피를 최근 28일 순판매(수량 − 취소 수량) 비율로 섞는다 (`usageScope: ORDER_TYPE_MIX`). 메뉴의 몫 = (메뉴 판매 몫 + k × 매장 전체 비율) ÷ (메뉴 판매 + k) 라 판매가 많을수록 메뉴 비율에 가깝다. k 는 매장마다 메뉴들의 포장 · 배달 비율이 판매 수가 적어 우연히 생기는 차이보다 얼마나 더 흩어졌는지로 정한다 (베타-이항 적률 추정, 근거 `orderTypeMixWeight`). 추정값이 5 보다 작으면 5 를 쓴다 (판매 1건뿐인 메뉴가 자기 비율 100% 를 쓰지 않게, 근거 `orderTypeMixSource: MENU`). 판매된 메뉴가 2개 미만이거나 차이가 우연 수준이면 k 없이 모든 메뉴에 매장 전체 비율을 쓴다 (`STORE`, `orderTypeMixWeight` 없음). 유형 미상은 실제 차감처럼 `ALL` 줄만, 판매 이력이 없으면 매장(`ALL` + 매장 전용) 사용량만 쓴다 (`NO_SALES`). 옵션은 예상 소모에 넣지 않아 실제 장부와의 차이가 오차에 들어간다.
      - 지금 예측은 `AgentForecastService.dailyForecasts`, 과거 표본의 예측은 `AgentForecastService.forecastsByStartDay`(시작일 d 이전에 만든 가장 늦은 실행, 과거 기준일 백필은 [ai.md 수요 예측](ai.md#수요-예측))다. 버전은 둘 다 `app.forecast.model-version`.
      - 표본 시작일 = max(오늘 − 90일, 그 품목의 첫 판매 차감일) ~ 마지막 완료일 − n + 1. 마지막 완료일 = 어제와 판매 수집 완료일(`IntegrationService.salesCompleteThrough`) 중 이른 날 (완료일을 모르면 어제). 기간 안에 소모가 없는 날은 0 으로 센다. 분위수는 선형 보간(type 7)이고 소수 셋째 자리에서 반올림한다.
      - 예측 없는 메뉴(예: 판매 14일 전 신메뉴 밤라떼)는 그 메뉴 몫만 채운다 (근거 `filledMenus`: 메뉴 · 하루 판매 추정 · 출처 `SALES` · `OWNER` · 첫 판매일). 채울 값도 없는 메뉴가 **하나라도** 있으면 E(n)을 구하지 않는다 (메뉴를 빼고 계산하지 않는다, 근거 `missingMenus`). 화면은 "메뉴에 하루 예상 판매량을 넣으면 반영해요"라고 안내한다.
      - 표본도 그 기간 예측이 하나라도 비면 예측 표본이 아니다. 다만 예측 없는 신메뉴(기간 전에 팔린 적 없음)는 첫 판매일 전에 끝나는 기간이면 0 으로 센다 (출시 전이라 실제도 0). 출시 뒤 기간은 오차 표본에서 빠진다. 그래서 오차 표본이 28개 아래로 줄면 ②로 넘어가고, 과거 기록에 거의 없는 신메뉴 몫(근거 `newMenuUse`)을 더한다. 출시 뒤 실제 소모가 표본에 조금 들어가 겹칠 수 있다 (넉넉한 쪽). n 이 14일(모델 예측 길이)보다 길면 E(n)을 구하지 않는다 (근거 `horizonExceeded`).
      - 과거 기준일 예측은 모델 학습 기간과 겹칠 수 있어 오차가 실제보다 작게 나올 수 있다 (근거 `errorInSample`). 95% 는 초기 운영 기준이고 실제 소모가 기준을 넘는 빈도로 검증한다.
    - **목표 확보 수량** (`InventoryPolicyCalculator`, `ml/nansogong_ml/replenishment/README.md` 3장)은 발주 검토 기준과 **따로** 계산한다 (목표를 못 구해도 발주 검토 기준은 정한다): 날별 예상 소모 = Σ 메뉴 예측 × 사용량, 날별 상한 차이 = Σ 메뉴 (상한 − 예측) × 사용량, 여유 재고 SS(n) = √(앞 n일 상한 차이²의 합). `target_qty` = (L + R)일 예상 소모 + SS(L + R). R 은 품목 주문 주기(`item.order_cycle_days`, 1 ~ 7, 기본 7. 디저트처럼 빨리 상하면 짧게)이고 근거 `reviewDays` 에 남긴다. 계산한 목표가 **최종 검토 기준 + R일 치 소모**((L + R)일 예상 소모 ÷ (L + R) × R)보다 작으면 그 값으로 올리고 올리기 전 값을 근거 `targetRaisedFrom` 에 남긴다 (`InventoryPolicyCalculator.raiseTarget`). 부족(재고 ≤ 검토 기준)인데 필요량이 0 이 되거나 채운 직후 다시 부족해지지 않게 하려는 것이다. 최종 검토 기준은 직접 지정이면 그 수량이다. 앞 14일 중 예측이 하루라도 비고 하루 판매 추정(발주 검토 기준과 같은 최근 판매 → 하루 예상 판매량)이 있는 메뉴는 예측이 빈 날을 같은 하루 몫(하루 판매 추정 × 1.5, 상한도 같은 값이라 여유 재고 몫은 배수에 들어 있다)으로 메운다 (`InventoryPolicyService.filledForecasts`). 근거 `targetFilledMenus` 에는 목표 기간(L + R일) 안에서 실제로 채운 날이 있는 메뉴만 남긴다. 하루 예상 판매량만 있는 신메뉴로 부족이 되면 목표도 있어야 하기 때문이다. 그래도 필요한 기간에 예측이 하루도 없는 메뉴는 빼고 계산하고 `menusWithoutForecast` 에 남긴다. 예측이 중간에 끊기면 끊긴 날까지만 본다. 못 정하면 비우고 근거 `targetReason`(`NO_FORECAST` · `FORECAST_TOO_SHORT`)을 남긴다.
      예) 라떼 1잔 우유 200ml, 예측 하루 40잔 · 상한 50잔, 배송 2일, 주문 주기 7일 → 계산값 72,000 + 6,000 = 78,000ml. 검토 기준이 25,800ml 면 하한 25,800 + 56,000 = 81,800ml 가 더 커서 `target_qty` 81,800ml
    - 정하지 못하면 기준을 **비우고**(0 이 아니다 → `NO_THRESHOLD`) `policy_basis.reason` 에 사유를 남긴다: `NO_USAGE`(쓰는 메뉴 레시피 없음) · `NOT_ENOUGH_HISTORY`(판매 기록 7일 미만이고 하루 예상 사용량도 없음). `NO_SUPPLIER` · `NO_LEAD_TIME` 은 배송 기간 기본값(1일) 전의 예전 근거에만 남아 있다.
    - 근거 `policy_basis` (camelCase): `method` · `autoReorderPoint` · `protectionDays` · `leadTimeDays` · `leadTimeSource` · `filledMenus` · `newMenuUse` · `leadTimeOrderCount` · `bufferDays` · `salesDays` · `maxDailyUse` · `expectedDailyUse` · `safetyFactor` · `expectedUse` · `errorP95` · `actualUseP95` · `sampleCount` · `sampleFrom` · `sampleTo` · `usageScope` · `errorInSample` · `horizonExceeded` · `missingMenus` · 목표 수량 근거(`targetQty` · `expectedUseTargetDays` · `safetyStockTargetDays` · `reviewDays` · `targetFilledMenus` · `menusWithoutForecast` · `targetReason`) · `forecastFrom` · `forecastModelVersion` · `forecastDataAsOf` · `dailyUse`(기준일부터 날별 예상 소모, 최대 14일) · `calculatedAt`. 재고 현황 응답의 `policy` 로 요약해 보여 준다. 데모 데이터에 미리 넣은 예전 모양(`basis` · `dailyUsage`)은 작업이 처음 돌 때 덮어쓴다.
    - **소진 예상일** (재고 현황 `expectedDepletionDate`, 구현-3-8): 읽을 때마다 지금 추정 재고에서 오늘부터 `dailyUse` 를 하루씩 빼서 0 이하가 되는 날. 추정 재고가 0 이하면 오늘이다. 예상 소모를 모르거나(산정 전 · 실패) 14일 안에 떨어지지 않으면 비운다. 입고 예정은 넣지 않는다.
    - 소비기한은 입고분(`receipt_item`) 기능이 생긴 뒤 재고 현황에 더한다.
18. **품목 부족 기준 설정** (#327, `GET` · `PUT /api/stores/{storeId}/inventory-items/{itemId}/reorder-setting`, `InventoryReorderSettingService`)
    - 모드: `AUTO`(17의 자동값) · `MANUAL`(사장님이 정한 수량, `item.manual_reorder_point`). 최종 기준 `reorder_point` = `MANUAL` 이면 직접 지정 수량, `AUTO` 면 자동값. 재고 현황 · 홈 · 부족 알림 · 발주 검토가 모두 이 값을 쓴다 (16).
    - 매일 계산은 직접 지정값을 덮어쓰지 않는다. 자동값과 근거(`policy_basis.autoReorderPoint`)는 직접 지정 중에도 계속 갱신하고, `AUTO` 로 돌아가면 그 최신 자동값을 바로 쓴다 (없으면 `NO_THRESHOLD`). 돌아가면 직접 지정 수량은 지운다.
    - 여유 일수 0 ~ 7 (기본 1). 직접 지정 중에도 저장해 두고 자동으로 돌아가면 쓴다. 자동 모드에서 바꾸면 커밋 뒤 그 매장을 다시 계산한다. 직접 지정에서 자동으로 돌아올 때는 값이 같아도 늘 다시 계산한다 (직접 지정 중에 바꾼 하루 예상 사용량 · 여유 일수는 근거에 아직 없다).
    - 하루 예상 사용량 `expectedDailyUse` (관리 단위, 0 보다 큼, `item.expected_daily_use`): 판매 기록 7일 미만 품목의 자동값(17 ④)에 쓴다. 통째로 바꾸는 PUT 이라 보내지 않으면 지운다. 자동 모드에서 바뀌면 커밋 뒤 다시 계산한다. 화면은 기준 산정 전(판매 기록 부족) · 값이 있음 · 지금 이 값으로 계산 중일 때만 입력 칸을 보여 주고, 사유 안내 '하루 예상 사용량 넣기'가 품목 상세(`?reorder=1`)의 기준 바꾸기 시트를 연다.
    - 주문 주기 `orderCycleDays` (1 ~ 7, 기본 7, `item.order_cycle_days`): 목표 확보 수량(17)을 (배송 기간 + 이 값)일 치로 잡는다. 목표는 모드와 관계없이 계산하므로 두 모드 모두 저장하고, 저장값 · 마지막 근거(`reviewDays`)와 다르면 모드와 관계없이 커밋 뒤 다시 계산한다. 직접 지정 수량이 바뀌어도(자동 → 직접 지정 포함) 커밋 뒤 다시 계산한다 (목표 하한이 최종 검토 기준을 쓴다). 보내지 않으면(null) 지금 값을 그대로 둔다 (이 칸을 모르는 예전 화면 · 호출이 그대로 동작하게).
    - 수량은 관리 단위다. 화면은 구매 단위(팩)로 받아 바꿔 보낸다 (예: 1팩 = 1,000ml, "5팩" → 5,000).
    - 검증: `MANUAL` 인데 수량 없음 · `AUTO` 인데 수량 있음 · 여유 일수 범위 밖 · 주문 주기 범위 밖 · 음수 · 하루 예상 사용량 0 이하 → 400. 다른 매장 403, 없는 품목 404, 사용 중지 품목 저장 409 (조회는 된다).
    - 재고 현황 응답 줄에 `reorderMode` 를 준다.

## 재고 부족 알림

재고 현황 상태(위 [재고 계산](#재고-계산) 16)로 재고 부족 알림(`suggestion` 의 `STOCK_ALERT`)을 만들고 닫는다 (구현-3-8, #142). LLM 이 아니라 서버 규칙이다 (`InventoryStockAlertService`).

1. **10분마다**(매시 5 · 15 · 25 … 분) 그리고 **서버가 켜질 때 한 번**(`InventoryStockAlertJob`) 품목이 있는 모든 매장의 사용 중 품목을 본다. 데모 데이터를 넣은 뒤 10분 안에 알림이 뜬다. 서버가 여러 대여도 한 대에서만 돌고, 켜질 때의 실행이 실패해도 서버 시작을 막지 않는다. `app.inventory.stock-alert-job-enabled=false` 면 등록하지 않는다 (테스트는 끈다).
2. 상태별로 한다.

    | 상태 | 하는 일 |
    |---|---|
    | `SHORTAGE` | 알림 저장 (`saveStockAlert`). 추정 재고 0 이거나 소진 예상일 ≤ 오늘 + 배송 기간(지금 주문해도 도착 전 · 도착날에 떨어진다)이면 `URGENT`, 그 밖은 `WARNING`. 소진 예상일 · 배송 기간을 모르면 재고 0 일 때만 `URGENT` |
    | `CHECK_NEEDED` (음수) | 새로 만들지도 닫지도 않는다. 부족이 아니라 기록 확인 문제지만, 이미 있던 부족 알림을 닫을 이유도 아니다 |
    | 그 밖 (`ENOUGH` · `NO_THRESHOLD` · `NOT_INITIALIZED`), 사용 중지 · 삭제 품목 | 결정 전 알림을 `EXPIRED` 로 닫는다 (`expireStockAlert`) |

3. 업무 키는 품목마다 `STOCK_ALERT:{itemId}` 다. 결정 전 최신 알림과 긴급도가 같고 소진 예상일이 당겨지지 않았으면 새 버전을 만들지 않는다. 추정 재고 숫자만 바뀌거나 소진 예상일이 미뤄진 것은 새 버전 사유가 아니다 (최신 재고는 재고 현황이 보여 준다). 긴급도가 바뀌거나, 소진 예상일이 앞당겨지거나 처음 생기거나, 만료 · 승인된 뒤 다시 부족하면 새 버전을 만든다. 사장님이 **확인 · 반려**한 알림(`POST /api/stores/{storeId}/inventory-items/stock-alerts/{suggestionId}/decisions` · `{ decision: ACKNOWLEDGED | REJECTED }`, #404)은 같은 부족 구간에서 다시 만들지 않고, 긴급도가 오를 때(`WARNING` → `URGENT`)만 새 버전을 만든다. 부족이 풀리면 만료 버전을 하나 덧붙여 구간을 닫고, 다시 부족해지면 새 알림이다. 부족 해소 · 재부족은 10분 회차에서 본 상태로만 판단한다 (회차 사이에 풀렸다가 같은 긴급도로 다시 부족해지면 같은 구간으로 본다). 같은 결정을 다시 보내면 옛 버전이어도 지금 상태를 그대로 돌려준다. 주간 재고 정비 알림도 같은 API 로 확인 · 반려한다. 승인 기록(`approval`)은 남기지 않는다 (`approval.decision` 에 확인이 없다).
4. 제목은 "우유 재고 부족"(재고 0 이면 "우유 재고 없음"), 요약은 "추정 재고 18,000ml · 발주 검토 기준 19,200ml · 12월 3일 소진 예상" 이다 (기준 · 소진 예상일이 없으면 뺀다).
   - `payload`: `itemId` · `itemName` · `unit` · `estimatedQty` · `reorderPoint` · `targetQty` · `expectedDepletionDate`(YYYY-MM-DD) · `leadTimeDays` (없으면 null)
   - `evidence`: `source`(`SERVER_RULE`) · `rule` · `stockStatus` · `baseType` · `baseAt` · `lastChangedAt` · `judgedAt` · `policyBasis`(운영 기준 근거 요약 · 예측 버전 · 예측 기준 시각, 산정 전이면 null)
5. `change_source` 는 첫 버전 `AI_GENERATED`, 이후 `REANALYZED` 다. 서버 규칙용 값이 표에 없어서다. 서버 규칙인지는 `evidence.source` 로 구분한다.
6. 품목마다 따로 커밋한다. 한 품목 · 매장이 실패해도 나머지는 반영되고, 실패한 것은 다음 회차에 다시 맞춰진다.
7. 운영 기준이 매일 바뀌면(위 [재고 계산](#재고-계산) 17) 다음 10분 회차에 알림도 따라 바뀐다. 알림의 "발주 신청"은 그 품목으로 [발주 제안](#발주-제안)을 시작한다 (1. 열린 추천안이 있으면 그 추천안을 준다). 화면 버튼 연결은 프론트에서 한다.

## 주간 재고 정비 알림

일주일 단위 재고 실사 · 정비 알림이다 (UF-11 1단계). 재고 부족 알림과 같은 `suggestion` 의 `STOCK_ALERT` 로 저장해서 같은 목록 API(`GET …/agent/suggestions`)로 읽는다. LLM 이 아니라 서버 규칙이다 (`InventoryCountReminderService`).

1. **매주 월요일 09:00** (Asia/Seoul) 그리고 **서버가 켜질 때 한 번**(`InventoryCountReminderJob`) 품목이 있는 모든 매장에 그 주 알림을 하나 만든다. 요일 · 시각은 고정이다 (알림 설정은 [범위 밖](#현재-범위-밖)). 서버가 켜질 때는 놓친 그 주 알림을 채운다. `app.inventory.count-reminder-job-enabled=false` 면 등록하지 않는다 (테스트는 끈다).
2. 정비 주는 월요일 09:00 에 바뀐다. 월요일 08:59 는 아직 지난주다. 업무 키는 `STOCK_COUNT:{그 주 월요일 YYYY-MM-DD}` 이고 `business_date` 도 그 월요일이다.
3. 한 주에 하나다. 그 주 알림이 이미 있으면 상태와 관계없이 만들지 않는다. 새 주 알림을 만들 때 지난주들의 결정 전 정비 알림을 `EXPIRED` 로 닫는다. 재고 부족 알림 작업은 업무 키가 `STOCK_ALERT:{itemId}` 인 것만 닫으므로 정비 알림을 건드리지 않는다.
4. 사용 중이고 초기 재고가 있는 품목에서 **먼저 셀 품목을 최대 5개** 고른다. 순서는 사유 → 마지막 실사(초기 재고 포함)가 오래된 순 → 이름 순이다.

    | 사유 (`reason`) | 조건 |
    |---|---|
    | `CHECK_NEEDED` | 추정 재고가 음수 (기록이 어긋났다) |
    | `SHORTAGE` | 부족 (발주 전에 실제 수량 확인) |
    | `NOT_COUNTED` | 마지막 실사가 7일보다 오래됨 |

5. 셀 품목이 없어도 알림은 만든다 (정비 시간 안내는 매주 고정). 초기 재고가 있는 사용 중 품목이 하나도 없는 매장은 건너뛴다.
6. 제목은 "이번 주 재고 정비할 시간이에요", 긴급도는 `NORMAL` 이다. 요약은 "추정 재고와 실제 수량이 다를 수 있는 품목 3개만 확인하면 돼요" (5개보다 많으면 "확인할 품목 8개 중 먼저 볼 5개를 골랐어요", 없으면 "꼭 확인할 품목은 없어요. …").
   - `payload`: `kind`(`WEEKLY_COUNT`) · `weekStart` · `items`(`itemId` · `itemName` · `reason` · `baseAt`) · `candidateCount`(5개로 자르기 전 수)
   - `evidence`: `source`(`SERVER_RULE`) · `rule` · `judgedAt`
7. 고른 품목은 그 주 동안 바뀌지 않는다. 어느 품목을 이미 셌는지는 화면이 재고 현황(`baseType` · `baseAt`)과 알림 생성 시각을 비교해 보여 준다. 사장님은 [재고 부족 알림](#재고-부족-알림) 3의 결정 API 로 정비 알림을 확인(`ACKNOWLEDGED`) · 반려한다.

## 품목 구매 단가

품목 등록 · 수정(`POST` · `PUT /api/stores/{storeId}/inventory-items…`)에서 구매 단가를 받아 원가 계산에 쓰는 관리 단위 단가로 바꾼다 (#91).

1. 요청의 `packPrice` 는 구매 단위 1개 가격이다 (원 단위 정수, 0 이상, 12자리까지). 구매 단가 자체는 저장하지 않는다.
2. 포장 규격(`packSize`) 없이 `packPrice` 를 보내면 400 ("포장 규격을 먼저 넣어 주세요"). 아무것도 저장하지 않는다.
3. 관리 단위 단가 = `packPrice` ÷ `packSize` (소수 넷째 자리 반올림). 예) 원두 1봉(1000g) 25,000원 → 1g 25원. 수정할 때는 요청의 새 `packSize` 로 계산한다.
4. 계산한 단가가 지금 단가(`item.unit_cost`)와 다를 때만 같은 트랜잭션에서 `recordManualCost` 로 단가 이력(`MANUAL`)을 남기고 `item.unit_cost` 사본을 갱신한다. 같으면 이력을 늘리지 않는다. 적용 시작은 서버 저장 시각이다 (요청으로 받지 않는다).
5. `packPrice` 를 보내지 않으면 단가는 그대로다. 수정(`PUT`)의 "비운 칸은 지운다"의 예외다. 포장 규격만 바꾸거나 지워도 관리 단위 단가는 그대로다. 단가 이력은 지우거나 고치지 않는다.
6. 응답의 `unitCost` 는 저장된 관리 단위 단가, `packPrice` 는 `unitCost` × `packSize` 를 원 단위로 반올림한 값이다. 둘 중 하나가 없으면 `packPrice` 는 null 이다.

## 거래처 · 품목 구매 설정

거래처 관리(`GET` · `POST /api/stores/{storeId}/suppliers`, `GET` · `PUT` · `DELETE …/suppliers/{supplierId}`)와 품목 구매 설정(`GET` · `PUT /api/stores/{storeId}/inventory-items/{itemId}/purchase-setting`)이다 (#189). 모두 `checkOwner` 를 먼저 한다.

1. 등록한 거래처의 출처는 `REGISTERED` 다. 칸: 이름(100자) · 주문 방식(`API` · `BROWSER` · `MANUAL`, 필수) · 연락처(255자, 자유 입력) · 배송 기간(`lead_time_days`, 0 ~ 365 정수, 0 = 당일). 배송 기간을 비우면 모르는 값(null)이다. 0일로 보지 않는다.
2. 수정(`PUT`)은 보낸 값으로 통째로 바꾼다. 비운 연락처 · 배송 기간은 지운다. 출처는 바꾸지 않는다.
   - 삭제(`DELETE`, 204)는 아무도 참조하지 않는 거래처만 한다 (#567). 그 거래처로 낸 발주가 있거나(상태 무관) 주 거래처로 둔 품목이 있으면(사용 중지 품목 포함) 409 다. 품목 수는 재고 쪽 계약 `countByDefaultSupplier` 로 센다. 등록 · 수정과 같은 매장 잠금 안에서 확인하고 지운다. 없거나 다른 매장 거래처면 404.
3. 같은 매장에서 앞뒤 공백을 지운 이름이 같으면 409 다 (대소문자는 구분). 수정은 이름을 바꿀 때만 확인한다. 직접 발주가 이름으로 만든 거래처와도 겹치지 않게, 등록 · 수정은 직접 발주 등록과 **같은 매장 advisory lock** 안에서 한다 ([직접 발주 · 입고 확정](#직접-발주--입고-확정) 4). 표에 매장 · 이름 UNIQUE 는 없다.
4. **오프라인 거래처는 API 연동을 하지 않는다** (#552). 오프라인 거래처는 단골 가게(`MANUAL`)이고, 발주는 [단골 가게 주문 대기](#단골-가게-주문-대기--결과-입력)로 한다. `API` 값과 #411 의 보내기 코드는 남아 있지만 새 기능 · 데모 데이터 · 화면에서 쓰지 않는다 (제거는 #553). 신규 판매처 검증(`verify_status`)도 아직 쓰지 않는다.
5. 품목 구매 설정은 주 거래처(`default_supplier_id`) + 구매 설정(`purchase_config`)을 통째로 바꾼다. 비운 칸은 지운다. 사용 중지 품목도 저장할 수 있다. **주 거래처는 필수다** (#615): 비우면 400 `주요 거래처를 하나 골라 주세요` 이고 아무것도 바꾸지 않는다. 모든 품목이 주 거래처 기준으로 [발주 제안](#발주-제안)을 받게 하려는 것이다. 품목 등록(`POST …/inventory-items`)은 구매 설정과 따로 저장되므로 주 거래처를 받지 않는다 (화면이 등록 뒤 바로 구매 설정을 저장한다). 주 거래처가 없는 예전 품목은 그대로 읽힌다.
6. 주 거래처는 같은 매장 거래처여야 한다 (아니면 400). 확인은 발주 쪽 계약 `getSuppliersByIds` 로 한다.
7. `purchase_config` 키 (DTO 로 고정 · 검증): `productRef`(100자) · `productUrl`(http · https, 대소문자 무관, 500자) · `optionId`(100자) · `searchKeyword`(100자, 쇼핑몰에서 찾을 검색어. 비우면 품목명) · `maxUnitPrice`(관리 단위 1당 최대 가격, 0 이상, 소수 넷째 자리까지) · `allowedPriceIncreaseRate`(0 ~ 1, 0.1 = 10%) · `substitutes`(`brands` · `specs` · `storageTypes`(`ROOM` · `REFRIGERATED` · `FROZEN`), 목록마다 20개 · 이름 50자까지). 문자열은 앞뒤 공백을 지우고, 빈 문자열 · 빈 목록은 비운 것으로 본다. 목록 안의 빈 값(`brands: [""]`)은 400이다. 모든 칸이 비면 설정을 지운다. 예) 우유: 상품 P-1001 · 1ml 당 최대 3원 · 가격 상승 10% 까지 · 대체는 규격 1L · 냉장만.
8. 지금은 저장 · 조회만 한다. 포장 규격은 `purchase_config` 에 두지 않는다. 구매 수량 계산은 품목의 `pack_size` 만 쓴다.
9. 읽을 때 모르는 키는 버린다. 예전 모양(데모 데이터의 `maxUnitCost` · `compareBy` 등)이 남아 있어도 품목을 읽는 API 가 깨지지 않게 하려는 것이다. 이 API 로 다시 저장하면 지금 키만 남는다. `substitutes` 가 없으면 대체 조건을 정하지 않은 것이다 (대안 판단은 [발주 제안](#발주-제안) 9).
10. **주문 방법**은 주 거래처의 주문 방식과 구매 설정으로 정해진다. 새 칸을 두지 않는다. 구매 설정 응답에 거래처 연락처(`contact`)도 준다.

    | 주 거래처 | 구매 설정 | 품목 상세 "주로 사는 곳"에 보이는 것 | 예 |
    |---|---|---|---|
    | 단골 가게 (`MANUAL`) | — | 거래처 이름 · 연락처(전화번호) | 동네우유상회 010-1234-5678 |
    | 온라인 쇼핑몰 (`BROWSER`) | `productUrl` 있음 | 쇼핑몰 이름 · 지정 상품 링크 | 쿠팡 상품 주소 |
    | 온라인 쇼핑몰 (`BROWSER`) | `productUrl` 없음 | 쇼핑몰 이름 · 찾는 이름(`searchKeyword`, 없으면 품목명) | 쿠팡에서 "우유 1L" |
    | 없음 (주 거래처 필수 전 예전 품목만) | — | 주 거래처를 정하라고 안내한다 | |

    - 주문 방법은 설정 정보이고 주문 버튼이 아니다. 재고가 부족하면 어느 거래처든 [발주 제안](#발주-제안)으로 주문한다 (품목 상세 [발주 추천 받기] → 승인). 단골 가게의 전화 · 문자는 승인 뒤 연락 화면에서만 연다 ([단골 가게 주문 대기 · 결과 입력](#단골-가게-주문-대기--결과-입력)). 추천 없이 주문하면 입고 예정에 들어가지 않아 다음 날 같은 부족분이 다시 추천된다.

    - 품목 등록 · 수정 화면은 주 거래처를 하나만 받는다: 오프라인 거래처(단골 가게 `MANUAL`) 하나를 고르거나, 온라인 상품 페이지 주소(`productUrl`)를 넣는다. 상품 주소의 쇼핑몰 거래처(`BROWSER`)는 주소로 이름을 정해 만든다 (`쿠팡` · `네이버 쇼핑`, 그 밖은 사이트 주소. 예: `kurly.com`). 지금 온라인 주 거래처와 같은 사이트의 주소면 그 거래처를 그대로 둔다 (이름 · 배송 기간 유지). 주요 거래처를 고르지 않았으면(오프라인 거래처를 고르지 않음 · 쇼핑몰 상품을 고르지 않음) 저장을 막고 `주요 거래처를 하나 골라 주세요` 를 보여 준다 (#615). 오프라인 거래처는 주문 방식과 관계없이 "부족하면 {이름} 기준으로 발주 추천을 만들어요"로 안내하고, 연락처는 승인 뒤 연락 화면에서 쓴다고 알린다 (위 주문 방법). 화면은 `쿠팡` · `네이버 쇼핑` 이름으로 검색 주소를 만든다. 검색어(`searchKeyword`)는 화면에서 더 받지 않지만 저장된 값은 그대로 쓴다. 쇼핑몰 연동(`integration_id`)은 발주 실행 기능에서 잇는다.
    - **쇼핑몰에서 찾아보기** (모바일 화면): 온라인은 상품 주소 칸 대신 [쇼핑몰에서 찾아보기]를 둔다. 누르면 제휴 쇼핑몰([11](#거래처--품목-구매-설정))을 고르고, 그 쇼핑몰 검색 화면(`{baseUrl}/search?sword={품목명}&pick=1&return_url=…/inventory/items/{id|new}/edit?mallPick=1`)으로 간다. 쇼핑몰은 `return_url` 이 허용 콜백 주소(`NANSOGONG_REDIRECT_URIS`)와 출처가 같을 때만 상위 10개 상품을 보여 주고, 상품 상세의 [등록]이 `mallKey` · `productRef` · `optionId` · `productName` · `sellerName` · `packAmount` · `packUnit`(`g` · `mL` · `개`) · `packKind` · `price` 를 붙여 돌려보낸다. 화면은 아는 쇼핑몰 · 상품 번호일 때만 받고, 상품 주소는 그 쇼핑몰 주소로 만든다(`{baseUrl}/goods/{productRef}`). 저장하면 그 `mallKey` 거래처(없으면 쇼핑몰 이름 · `BROWSER` · `mallKey` 로 등록)를 주 거래처로, `productRef` · `optionId` · `productUrl` 을 구매 설정으로 둔다. 한바구니 판매자는 거래처가 아니라 상품의 판매자다 (거래처는 쇼핑몰 하나). 쇼핑몰에 다녀오는 동안 입력 중인 값은 그 탭의 `sessionStorage` 에 1시간 둔다. 그 쇼핑몰 거래처는 목록의 `mallKey` 조건으로 찾고, `mallKey` 없는 같은 이름의 거래처가 있어 만들지 못하면(409) 그 이유를 안내한다.
    - 품목 등록 · 수정 화면 순서: 품목명 → 분류 · 관리 단위 → 주요 거래처 → 포장 규격 · 구매 단가. 포장 규격 · 구매 단가는 오프라인이거나 온라인 상품(쇼핑몰)이 정해졌을 때만 묻는다. 묻지 않으면 저장된 값을 그대로 둔다. 쇼핑몰에서 상품을 고르면 그 상품의 용량 · 포장 모양 · 판매가로 한 번 채우고 사장님이 고칠 수 있다. 새 품목은 관리 단위도 상품 용량 단위(`g` → `G`, `mL` → `ML`, `개` → `EA`)로 맞춘다. 관리 단위를 바꿀 수 없는데 단위가 다르면 포장 규격은 직접 입력하게 한다.
    - 앱은 화면 크기와 관계없이 모바일 화면이라 **지금은 모든 기기에서 쇼핑몰에서 찾아보기를 쓴다**. 상품 주소 입력(데스크톱 분기)은 실행되지 않는다. 다시 살리면 제휴몰 상품 주소가 주소 이름의 `BROWSER` 거래처를 따로 만들지 않게(같은 쇼핑몰 거래처가 둘이 되지 않게) 막아야 한다.
    - 연락처는 개인 휴대폰일 수 있어 AI 입력 · 로그 · 추적에 넣지 않는다. 화면에 보여 줄 때는 서버 응답을 그대로 쓴다 ([AGENTS.md 비밀값 · 개인정보](../../AGENTS.md#4-1-비밀값--개인정보)).
    - 지금 화면은 쇼핑몰 검색 화면을 열어 줄 뿐이다. 포장 · 용량을 관리 단위로 환산해 총비용이 가장 싼 상품을 고르는 것은 발주 제안(P3, #162)에서 한다. 실제 쿠팡 주문은 [현재 범위 밖](#현재-범위-밖)이다.
11. **제휴 쇼핑몰** (#463 · #457 결정 5): 발주 제안이 대안을 찾는 쇼핑몰 목록은 설정 `app.purchase.partner-malls`(`key` · `name`)다. 지금은 시연용 데모 쇼핑몰 `saebyeok`(새벽곳간) · `hanbaguni`(한바구니).
    - 거래처의 `mallKey`(`supplier.mall_key`)가 그 거래처가 어느 제휴몰인지 잇는다. 쇼핑몰 이름으로 대조하지 않는다. 등록 · 수정 때 보낼 수 있다 (선택, 앞뒤 공백 제거, 비우면 지운다). 수정은 통째로 바꾸므로 화면은 기존 `mallKey` 도 다시 보낸다.
    - 거래처 목록(`GET …/suppliers`)에 `mallKey` 를 주면 그 제휴몰 거래처만 준다 (매장 안에서 하나뿐이라 0 · 1건, `name` 도 주면 둘 다 맞아야 한다).
    - 설정에 없는 키 · 쇼핑몰(`BROWSER`)이 아닌 주문 방식이면 400, 같은 매장에 그 키 거래처가 이미 있으면 409 (매장 안에서 유일, 부분 UNIQUE 인덱스). 확인은 이름 중복과 같은 매장 잠금 안에서 한다.
    - 거래처로 등록하지 않은 제휴몰 후보를 승인하면 그 쇼핑몰 거래처를 `DISCOVERED` · `BROWSER` · 이름 = 설정의 쇼핑몰 이름 · 배송 기간 모름으로 만든다 (`PurchaseSupplierService.findOrCreateMallSupplier`, 같은 매장 잠금). 같은 이름의 거래처가 있어도 만든다 (이름으로 잇지 않는다). 쇼핑몰 연결 안내는 화면이 승인 응답의 `supplierCreated` 를 보고 한다.

## 발주 · 구매

1. 예측 · 재고 · 미입고 · 배송 기간으로 **Spring이 필요량을 계산**한다. 데이터가 없는 것(동기화 실패 · 미수신)을 실제 0으로 처리하지 않는다.
2. **주 거래처의 지정 상품부터 확인한다.** 조건이 맞으면 다른 후보를 찾지 않는다.
3. 다음이 **확인됐을 때만** 대안을 찾는다: 품절 · 배송 불가 · 거래 중단 · 설정한 가격 기준 초과. 로그인 만료 · 조회 오류 · 실행기 오프라인은 거래 불가가 아니다. 재인증 · 대기로 처리한다.
4. 대안은 허용 브랜드 · 규격 · 보관 방식 · 납기를 검증한다. 포장 수량을 관리 단위로 바꾼 뒤 **배송비를 포함한 총비용**으로 비교한다.
5. 가격 상승 기준은 같은 거래처의 비교 가능한 상품 이력으로 정한다. 현재 원가를 무조건 기준으로 쓰지 않는다. 대안으로 샀다고 주 거래처를 자동으로 바꾸지 않는다.
6. 상품 · 판매자 · 옵션 · 수량 · 총액 · 배송 조건을 검증한 뒤 버전을 붙여 제안으로 저장한다.
7. **사장님이 주문마다 승인한다.** 소액 · 반복 주문이라도 승인을 건너뛰지 않는다. 한도 · 품목 · 주기만 정하는 포괄 위임은 지원하지 않는다.
8. 실행 직전에 실제 조건을 승인 범위와 다시 비교한다. 다르면 새 제안 버전으로 다시 승인받는다. 승인된 계획과 `approved_scope` 는 덮어쓰지 않는다.
9. 주문은 승인된 상품 · 옵션 · 수량만 처리한다. 장바구니에 있던 무관한 상품을 함께 결제하지 않는다. 승인 뒤 다른 상품으로 바꾸지 않는다. 로그인 세션이 연결됐다고 구매 승인이 된 것은 아니다.

## 발주 필요량

재고가 부족한 품목을 몇 개 사야 하는지 Spring 이 계산한다 (구현-3-3 발주 수량, UF-12 1단계, #222). 화면 API 는 `GET /api/stores/{storeId}/purchase-orders/needs`, 계산은 `PurchaseNeedCalculator` · `PurchaseNeedService` 다. AI 가 없어도 이 목록을 보고 직접 주문할 수 있다.

1. 필요량(관리 단위) = 목표 확보 수량(`target_qty`) − 추정 재고 − 입고 예정. 0 아래면 0. 구매 수량 = ⌈필요량 ÷ 품목 `pack_size`⌉ (구매 단위 정수). 포장 규격은 품목의 `pack_size` 만 쓴다 ([거래처 · 품목 구매 설정](#거래처--품목-구매-설정) 8).
2. 입고 예정 = 열린 발주 줄의 (주문 수량 − 도착 합) × `units_per_order`. 줄 `RECEIVED` · `REJECTED` · `CLOSED_REMAINING`, 발주 `RECEIVED` · `CLOSED` · `CANCELED` 는 뺀다. 결과 불명(`NEEDS_CHECK`) 발주는 **넣는다** (빼면 같은 부족분으로 또 주문이 나갈 수 있다). 도착 합에는 파손 · 오배송도 넣는다 ([직접 발주 · 입고 확정](#직접-발주--입고-확정) 8과 같은 기준). 줄마다 더 많이 도착했으면 0으로 본다. 재고 현황(`/inventory-items/stocks`)에도 `incomingQty` 로 준다 (없으면 0, 추정 재고에는 들어 있지 않다).
3. 추정 재고 · 입고 예정 · 주 거래처를 한 트랜잭션(`REPEATABLE_READ`)에서 읽는다. 입고 확정 직후 같은 양을 재고와 입고 예정에 두 번 세지 않게 하려는 것이다.
4. 저장하지 않는다. 요청 때마다 계산한다. 발주 제안에는 계산 근거를 `evidence` 로 남긴다.
5. 목록 대상은 사용 중 품목 가운데 상태가 `SHORTAGE` 이거나 먼저 할 일이 있는 품목(`NOT_INITIALIZED` · `CHECK_NEEDED`)이다. 기준 산정 전(`NO_THRESHOLD`) · 여유(`ENOUGH`)는 넣지 않는다. 필요량을 계산한 품목이 먼저, 그다음 계산하지 못한 품목이고, 같은 무리 안에서는 이름 순이다.
6. 사유(`reasons`, 여러 개일 수 있다):

   | 사유 | 언제 | 필요량 · 구매 수량 |
   |---|---|---|
   | `NOT_INITIALIZED` | 초기 재고 없음 | null · null |
   | `CHECK_NEEDED` | 추정 재고가 0 미만 (실사 먼저) | null · null |
   | `NO_TARGET` | 목표 확보 수량 없음 | null · null |
   | `COVERED_BY_INCOMING` | 목표보다 모자라지만 입고 예정으로 채워짐 | 0 · 0 |
   | `NO_PACK_SIZE` | 포장 규격 없음 | 계산 · null |
   | `INCOMING_OVERDUE` | 입고 예정 가운데 발주의 도착 예정일(`expected_arrival`)이 오늘(한국 날짜)보다 앞인 양이 있음. 그 양은 `overdueIncomingQty` | 계산 (그 양도 입고 예정에 넣음) |
   | `NO_SUPPLIER` | 주 거래처 없음 | 계산 · 계산 |

7. 예) 우유 (1팩 = 1,000ml, 목표 116,000): 추정 20,000 · 12팩 주문에 0팩 도착 → 입고 예정 12,000 → 필요 84,000 → 84팩. 10팩 도착(정상 8 · 파손 1 · 오배송 1) 뒤에는 추정 28,000 · 입고 예정 2,000 → 86팩.
8. **도착 예정일이 지난 입고 예정**도 입고 예정에 넣는다 (실제로 오고 있을 수 있다. 빼면 같은 부족분으로 또 주문이 나갈 수 있다). 대신 `INCOMING_OVERDUE` 로 알려 사장님이 확인하게 한다. 도착 예정일이 없는 발주는 판단하지 않는다.
   - 끝내 안 올 수량은 사장님이 [안 온 수량 정리 · 발주 취소](#직접-발주--입고-확정)(13 · 14)를 해야 입고 예정에서 빠진다. 정리하지 않으면 아직 오는 중으로 계속 세어서, 그 품목은 `COVERED_BY_INCOMING`(필요량 0)으로 보일 수 있다. `INCOMING_OVERDUE` 가 붙은 품목은 거래처에 확인하고 정리한다. 도착 예정일이 없는 발주는 이 신호도 없다.
9. "언제까지 발주"(소진 예상일 − 배송 기간)는 아직 없다. 지금은 `SHORTAGE` 면 지금 발주다. 소진 예상일은 #118 2단계에서 더한다. 목표 확보 수량이 아직 산정 전인 품목은 `NO_TARGET` 이다 (예측으로 기준을 만드는 것은 #118).

## 발주 제안

AI 가 품목 하나의 후보(지정 상품 또는 대안 최대 2개)를 고르고, Spring 이 다시 계산 · 대조해 통과한 후보만 제안으로 저장한다 (구현-3-8 · 3-9, UF-12 1 ~ 4단계, #305 · #463). **품목 하나 = 작업 하나 = 제안 하나**다 (#452 결정 1). Python 그래프는 #39 · #460, 주고받는 모양은 [발주 제안 계약](../../contracts/purchase-suggest/README.md)이다. 검토 · 수정 · 승인은 [발주 추천안 검토 · 승인](#발주-추천안-검토--승인), 주문은 [발주 실행](#발주-실행)이다.

1. **발주 신청** `POST /api/stores/{storeId}/purchase-orders/suggestion-jobs` (본문 `{ itemIds }` 필수 1 ~ 20개, `PurchaseSuggestService`): 품목마다 따로 처리한다 (요청 순서, 같은 품목은 한 번). 없거나 다른 매장 · 사용 중지 품목이 하나라도 있으면 404. 재고 부족 알림의 "발주 신청"은 그 품목 하나를 보낸다.
   1. 그 품목의 지금 업무 키(2)에 **열린 추천안**(검토 대기 `PENDING` · 보류 `ON_HOLD`)이 있으면 새로 만들지 않고 `started` 에 그 추천안 번호(`suggestionId`)를 준다 (`created: false` · `job: null`, #457 결정 3).
   2. 작업에 넣지 않는 품목은 `skipped` 에 사유와 함께 준다: `NO_NEED`(필요량 null · 0, 발주 필요량 사유는 `needReasons`) · `NO_SUPPLIER`. 단골 가게(`MANUAL`)는 구매 수량을 계산하지 못했으면(포장 규격 없음 등) `NO_NEED` 다. `MANUAL_SUPPLIER` 사유는 더 쓰지 않는다 (#423 전 응답).
   3. **단골 가게**(`MANUAL`)는 AI 작업 없이 Spring 이 바로 제안을 저장하고 `started` 에 그 제안 번호를 준다 (`created: true` · `job: null`). 모양은 아래 11.
   4. 아니면 작업을 시작한다: 작업 행 `request_params = { supplierId: 그 품목의 주 거래처, itemIds: [itemId] }`, 작업 입력은 `{}`. 같은 업무 키 작업이 진행 중이면 그 작업을 준다 (`created: false`).
   - 새로 시작한 작업이 하나라도 있으면 202, 아니면 200. Python 에 넘기지 못하면 503 · 500 이고, 그 전에 시작한 품목 작업은 남는다 (다시 누르면 그 작업을 준다).
2. **업무 키** = `purchase:store:{storeId}:item:{itemId}:{그 품목에서 가장 최근에 결정(승인 · 반려)된 발주 제안 번호, 없으면 0}`. 결정 전에 다시 추천받으면 같은 업무의 새 버전(옛 버전은 대체됨), 결정하면 그 품목의 다음 추천은 새 키다 (같은 품목을 하루 두 번 발주할 수 있다). 다른 품목의 결정으로는 바뀌지 않는다. 품목마다 하나만 승인되므로 같은 품목의 중복 승인이 없다 (#452).
3. **맥락** `GET /internal/ai-jobs/{jobId}/purchase-context`: 주 거래처(연락처는 넣지 않는다) · 제휴 쇼핑몰(`partnerMalls`) · 품목 하나의 필요량(맥락 때 다시 계산) · 구매 설정 · `neededBy`(지금은 항상 null, #118 2단계).
   - `partnerMalls` = 설정 `app.purchase.partner-malls` 순서대로 `{ mallKey, name, supplierId }`. 주 거래처와 `mall_key` 가 같은 쇼핑몰은 뺀다. `supplierId` = 그 `mall_key` 를 가진 이 매장 거래처, 없으면 null ([거래처 · 품목 구매 설정](#거래처--품목-구매-설정) 11).
   - 거래처가 없거나 `MANUAL` 로 바뀌었으면 409 (대안 추천 받기 작업은 단골 가게 `MANUAL` 도 받는다, 아래 12). 품목의 주 거래처가 작업을 시작한 거래처가 아니게 됐거나 품목이 사용 중지됐으면 409 (다시 발주 신청한다). 여러 품목을 담은 예전 작업도 409.
4. **상품 확인** `POST /internal/ai-jobs/{jobId}/purchase-lookups` (`LOOKUP_PRODUCT` · `SEARCH_PRODUCTS`, `PurchaseProductLookupService`): Spring 이 쇼핑몰의 주문 방식대로 조회하고 [실행기 결과 모양](../../contracts/executor/README.md#결과)으로 동기 응답한다. 조회 실패도 200 + 상태다.
   - 쇼핑몰: `supplierId` · `mallKey` 가 둘 다 없거나 주 거래처 번호면 주 거래처, 맥락의 제휴몰이면 그 쇼핑몰 (등록한 제휴몰은 `supplierId`, 아니면 `mallKey`. 등록한 제휴몰을 `mallKey` 로 가리켜도 받는다: 작업 도중 등록될 수 있다). 조회 기록은 제휴몰이면 등록 여부와 관계없이 `mallKey` 로 남긴다. 둘 다 보냈거나 맥락에 없는 쇼핑몰이면 400.
   - `BROWSER`(제휴몰 포함): Spring 이 쇼핑몰 상품 조회 API(`…/shop/v1`)를 직접 부른다 (실행기 화면 읽기 대신, #580). 목업 주소(`SHOP_BASE_URL`)가 있으면 목업 하나가 모든 쇼핑몰 조회를 받는다 (로컬 · dev. 🚨 한계: 모든 쇼핑몰이 같은 목업 상품을 본다). 비어 있으면 쇼핑몰마다 그 쇼핑몰(`app.purchase.partner-malls`)의 `{serverUrl}/shop/v1` 을 부른다 (prod, [데모 쇼핑몰 조회 API](../../demo-mall/README.md#상품-조회-api-shopv1)). 쇼핑몰 키(`mall_key`)가 없는 쇼핑몰 거래처는 조회할 곳이 없어 `LOOKUP_ERROR`.
   - `API`: 거래처 서버 상품 목록(`/supplier/v1/products`)에서 `sku` 로 찾는다. 옵션이 없는 상품이라 `options: []`, 판매자 = 응답의 거래처 이름, 도착 예정일 = 오늘(한국) + 상품 `leadTimeDays`. 검색은 이름에 검색어가 들어간 상품 (띄어쓰기 · 대소문자 무시). 🚨 한계: 거래처 서버 주소가 하나(`SUPPLIER_BASE_URL`)이고 거래처 행과 거래처 서버를 잇는 연동(`integration_id`)을 아직 보지 않아, 매장의 `API` 거래처는 모두 같은 상품 목록을 본다. 주문 보내기([발주 실행](#발주-실행))도 같은 서버로 보낸다. 연동으로 잇는 것은 #388.
   - 응답 → 결과: 200 성공 (품절도 성공 + `inStock: false`, 이때 도착 예정일은 null) · 401 `NEEDS_AUTH`(`AUTH_REQUIRED` · `SESSION_EXPIRED`) · 상품 하나 404 `FAILED` · `PRODUCT_NOT_FOUND` · 그 밖 · 시간 초과(연결 3초 · 응답 10초) · 필수 칸 없음 · 요청과 다른 `productId` `FAILED` · `LOOKUP_ERROR`. `commandId` 는 Spring 이 만든다. 시각은 초 단위.
   - 상품 하나 조회 결과(실패 포함)는 Redis `purchase:lookup:{jobId}:{쇼핑몰 키}:{productId}` 에 1시간 남긴다 (그 쇼핑몰 그 상품의 마지막 결과. 쇼핑몰 키 = `supplier:{번호}` 또는 `mall:{키}`). 검색 결과는 남기지 않는다. 검증 · 저장이 이 기록과 대조한다.
5. **검증** `POST /internal/ai-jobs/{jobId}/purchase-plans/validate` (`PurchasePlanValidator`): 계획 = `{ itemId, designated: { supplierId, productRef, outcome }, candidates[] }`. 형식 오류(후보의 쇼핑몰이 `supplierId` · `mallKey` 중 정확히 하나가 아님 포함)는 400, 내용 문제는 200 + 문제 코드. 저장하지 않는다.
   - 응답 = `{ valid, issues, candidates[{ valid, issues, calculated }] }` (후보는 요청과 같은 순서). `valid` = 계획 전체 문제(`issues`)가 없고 통과한 후보가 하나 이상. 문제는 `{ code, message }` 다.

   | 코드 | 어디 | 언제 |
   |---|---|---|
   | `ITEM_NOT_IN_JOB` | 전체 | 계획 품목이 작업 품목이 아님 |
   | `SUPPLIER_MISMATCH` | 전체 | `designated.supplierId` 가 작업의 주 거래처가 아님, 또는 후보의 쇼핑몰이 주 거래처 · 맥락의 제휴몰이 아님 (제휴몰은 `supplierId` · `mallKey` 어느 쪽으로 가리켜도 같은 쇼핑몰) |
   | `TOO_MANY_CANDIDATES` | 전체 | 후보가 2개보다 많음 |
   | `NO_NEED` | 전체 | 필요량이 null · 0 |
   | `ALTERNATIVE_UNCONFIRMED` | 전체 | `designated.outcome` 이 후보를 만들 수 없는 결과 (`DESIGNATED_URL_ONLY` · `UNIT_UNKNOWN` · `OPTION_UNKNOWN` · `PRODUCT_DATA_INVALID`), 대안 추천 받기 작업인데 `MANUAL_SUPPLIER` · `OK` 가 아님 · 대안 추천 받기 작업이 아닌데 `MANUAL_SUPPLIER` (아래 12) |
   | `PRODUCT_MISMATCH` | 후보 | 이 작업에서 **그 쇼핑몰로** 조회하지 않은 상품 · 주문할 수 없는 상품(조회 실패 · 품절) · 조회 결과와 다른 상품명 · 판매자 · 가격 · 배송비 · 도착 예정일 · 조회 시각(`checkedAt` = 결과 `finishedAt`) · 옵션 · 포장 수량. 옵션은 상품에 옵션이 있으면 그중 하나, 없으면 `null` 이어야 한다 |
   | `PACK_UNIT_UNKNOWN` | 후보 | 상품 포장(`packUnit`)을 품목 관리 단위로 못 바꿈. `G` ← `g` ×1 · `kg` ×1000, `ML` ← `ml` ×1 · `l` ×1000, `EA` ← `ea` · `개` ×1 (대소문자 · 앞뒤 공백 무시). `unitsPerOrder` = `packQty` × 배수 |
   | `QTY_MISMATCH` | 후보 | `qty` ≠ ⌈필요량 ÷ `unitsPerOrder`⌉. 거래처 최소 주문 수량은 보지 않는다 |
   | `PRICE_LIMIT_EXCEEDED` | 후보 | 관리 단위 1당 가격(`unitPrice` ÷ `unitsPerOrder`, 소수 넷째 자리 HALF_UP) > `maxUnitPrice`, 또는 **후보 거래처** · 같은 품목 마지막 발주(`lastUnitPricesOf`) × (1 + `allowedPriceIncreaseRate`) 초과. 이력이 없거나 등록 안 된 제휴몰이면 상승률은 보지 않는다 |
   | `ARRIVAL_TOO_LATE` | 후보 | `expectedArrival` > `neededBy` (`neededBy` 가 null 이면 보지 않는다) |
   | `DUPLICATE_PRODUCT` | 후보 | 앞 후보와 같은 쇼핑몰 · 상품 · 옵션 (옵션 `null` 끼리도 같다). 쇼핑몰이 다르면 같은 상품이어도 괜찮다 |
   | `ALTERNATIVE_UNCONFIRMED` | 후보 | 아래 9 |
   | `SUBSTITUTE_NOT_ALLOWED` | 후보 | 아래 9 |

6. 계산 (`calculated`, 후보 값으로): 줄 금액 = `qty` × `unitPrice`, 총액 = 줄 금액 + 배송비. 🚨 가정: 배송비는 후보마다 한 번 센다 (같은 판매자 묶음 배송은 아직 반영하지 않는다).
7. **저장** (기존 `POST /internal/ai-jobs/{jobId}/suggestions`, `suggestionType: PURCHASE`): 저장 전에 payload(`{ itemId, designated, candidates[] }`, 후보마다 `lineAmount` · `totalAmount`)를 다시 검증한다(`checkSuggestion`). 계획 전체 문제가 없고 **모든 후보가 통과**해야 하며 후보 금액이 Spring 계산과 같아야 한다 (아니면 400, 저장 안 함. Python 은 통과한 후보만 보낸다). `PENDING` 만 받는다 (보류 `NEEDS_FIX` 없음). 그사이 필요량이 바뀌면 `QTY_MISMATCH` 로 저장이 거절될 수 있다.
   - 자동 대안 제안(`designated.outcome` = `OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE`)이면 Spring 이 저장할 때 `evidence.designatedCheck` = 이 작업의 주 거래처 지정 상품 조회 기록 `{ productName, price, inStock, expectedArrival, checkedAt }` 을 더한다 (`PurchasePlanService.designatedCheck`, #615). AI 가 쓴 값이 아니라 Spring 조회 기록이다 (Python 이 보낸 같은 키는 덮어쓰고, 자동 대안 제안이 아니면 지운다). 화면은 이것으로 "설정한 상품 '…'이 품절이라 대안을 찾았어요"를 보여 준다 (그래서 [대안 추천 받기]가 없다는 것도 알린다).
   - 저장하는 payload 는 Spring 이 고친 것이다: 후보를 Spring 이 계산한 `totalAmount` 오름차순으로 놓고(같으면 Python 이 보낸 순서), 후보 번호 `candidateId` 를 `C1` · `C2` 로 붙인다. **첫 후보가 추천**이다. 대안 추천 받기 결과는 예외로 기준의 주 거래처 줄이 `C1` 이고 대안이 총액 순으로 그 뒤다 (아래 12). 승인 요청은 이 번호로 후보를 고른다 (순서는 다시 정렬 · 새 버전에 바뀔 수 있어 쓰지 않는다).
8. 숫자 · 날짜 모양은 계약을 따른다: Spring 은 숫자, Python 은 Decimal 을 문자열로 보낸다 (둘 다 받는다).
9. **지정 상품 · 대안** ([발주 · 구매](#발주--구매) 2 ~ 4): `designated.outcome` 이 Python 이 주 거래처 지정 상품을 확인한 결과다. 맞지 않으면 그 계획의 후보마다 `ALTERNATIVE_UNCONFIRMED` 가 붙는다.
   - `OK`: 후보는 지정 상품 하나다 (주 거래처 · 구매 설정의 `productRef`, 설정에 `optionId` 가 있으면 그 옵션, `alternative: null`). 둘째 후보 · 다른 상품 · 대안 사유가 있으면 거절. `designated.productRef` 는 설정의 `productRef` 와 같아야 한다 (지정 상품 코드가 없으면 `NO_DESIGNATED_PRODUCT` 여야 한다).
   - 대안 결과(`OUT_OF_STOCK` · `PRODUCT_NOT_FOUND` · `PRICE_LIMIT_EXCEEDED` · `ARRIVAL_TOO_LATE` · `NO_DESIGNATED_PRODUCT`): 후보마다 `alternative.reason` = `outcome`, `alternative.designatedProductRef` = `designated.productRef` 여야 하고, 주 거래처의 지정 상품 자신은 후보가 될 수 없다. 대안은 같은 쇼핑몰(주 거래처)과 제휴몰에서 올 수 있다 (#457 결정 4. 찾는 순서는 Python).
   - `NO_DESIGNATED_PRODUCT` 는 지정 상품(코드 · 주소)이 없을 때만 된다 (`designated.productRef` 도 null). 주소만 있는 지정 상품도 지정 상품이다 (그런 품목은 Python 이 계획을 보내지 않는다, `DESIGNATED_URL_ONLY`).
   - 그 밖의 대안 사유는 **이 작업의 주 거래처 지정 상품 조회 기록**으로 확인돼야 한다 (제휴몰에서 조회한 기록은 보지 않는다): `OUT_OF_STOCK` = 성공 · 재고 없음, `PRODUCT_NOT_FOUND` = `PRODUCT_NOT_FOUND`, `PRICE_LIMIT_EXCEEDED` = 지정 상품을 5 의 가격 기준(주 거래처 이력)에 대면 넘음, `ARRIVAL_TOO_LATE` = 지정 상품 도착 예정일 > `neededBy`. 로그인 필요 · 조회 오류는 사유가 아니다.
   - 대체 허용 조건(`substitutes`)이 없으면 제한 없음 (주문마다 사장님이 승인한다). 있으면 조회 결과에 브랜드 · 규격 · 보관 칸이 없어 **상품 이름으로** 본다: `brands` · `specs` 는 목록 중 하나가 이름에 있어야 하고(띄어쓰기 · 대소문자 무시), `storageTypes` 는 이름의 `냉장` · `냉동` · `상온`/`실온`. 확인할 수 없으면 `SUBSTITUTE_NOT_ALLOWED`.
   - 대안 추천 받기 작업의 `OK`(쇼핑몰 주 거래처, 아래 12): 후보마다 `alternative` = `{ reason: OWNER_REQUESTED, designatedProductRef: designated.productRef }` 이고, 주 거래처의 지정 상품 자신(주 거래처 쇼핑몰 · 같은 상품 코드)은 후보가 될 수 없다. 같은 상품이라도 다른 쇼핑몰이면 된다. 지정 상품 조회 기록은 보지 않는다 (사장님 요청이라 확인된 사유가 필요 없다). 대안 추천 받기 작업이 아닌 계획의 `OWNER_REQUESTED` 는 거절한다.
   - `MANUAL_SUPPLIER`(단골 가게 대안 탐색, 아래 11 · 12): 후보마다 `alternative` = `{ reason: OWNER_REQUESTED, designatedProductRef: null }` 이고 `designated.productRef` 는 null 이다. 후보는 제휴몰에서만 온다 (단골 가게 자신은 `SUPPLIER_MISMATCH`). 지정 상품 조회 기록은 보지 않는다. 대안으로 샀다고 주 거래처를 바꾸지 않는다.
10. 예) 쿠팡 · 우유(필요 96,000ml): 지정 상품 P-1002(1L × 10개 = 10,000ml, 26,000원) 조회 → `OK` · 후보 하나 10개 = 260,000원 → 제안 저장 (`C1`). P-1002 가 품절로 조회됐으면 `OUT_OF_STOCK` 으로 쿠팡의 냉장 우유 1L(270,000원)과 새벽곳간의 냉장 우유 1L(253,000원, 배송비 포함)을 후보로 → 저장하면 `C1` = 새벽곳간(추천) · `C2` = 쿠팡.
11. **단골 가게 제안** (#423 · #552, `PurchaseSuggestService`): 단골 가게는 온라인으로 상품 · 가격을 확인할 수 없어 AI 조회 없이 Spring 이 만든다. 업무 키 · 버전 규칙은 위와 같다 (품목 하나 = 제안 하나).
    - `change_source` = `SYSTEM_GENERATED`. `designated` = `{ supplierId: 그 가게, productRef: null, outcome: MANUAL_SUPPLIER }`, 후보는 **단골 가게 줄** 하나(`C1`): 상품 코드 · 판매자 · 옵션 · 확인 시각(`checkedAt`) · 배송비 · 대안 · 쇼핑몰은 null, 상품명 = 품목명.
    - 수량 = [발주 필요량](#발주-필요량)의 구매 수량, 상품 1개 양(`unitsPerOrder`) = `pack_size`. 예상 단가 = 같은 가게 마지막 발주의 관리 단위 단가(`lastUnitPricesOf`) × `pack_size` (원 단위 반올림). 산 적이 없으면 단가 · 줄 금액 · 총액이 null 이다 (0원으로 채우지 않는다, 화면은 수량만). 도착 예정일 = 오늘 + 거래처 배송 기간 (모르면 null).
    - 상품 코드가 없는 후보가 단골 가게 줄이다. 단골 가게 제안(`MANUAL_SUPPLIER`)에만, 그 가게 거래처로만 있을 수 있고 AI 작업 저장은 단골 가게 줄을 받지 않는다 (400).
    - `evidence` = `{ source: SYSTEM, need{ targetQty, estimatedQty, incomingQty, needQty, packSize, orderQty, reasons }, manual{ lastUnitPrice, leadTimeDays } }`.
    - 수정은 위 수정과 같다 (금액을 모르면 금액은 null 그대로). **재생성**은 AI 를 부르지 않고 지금 필요량으로 다시 계산한 새 버전(`REGENERATE_REQUESTED`, 부모 = 기준)을 201 로 준다. 품목의 주 거래처가 그 단골 가게가 아니게 됐거나 구매 수량을 계산할 수 없으면 409.
    - **대안 탐색**은 아래 12 (대안 추천 받기)를 따른다. 단골 가게면 찾을 곳은 제휴몰뿐이다.
12. **대안 추천 받기** (#423 · #615) `POST /api/stores/{storeId}/purchase-orders/suggestions/{suggestionId}/alternative-jobs` (202 + AI 작업, `PurchaseSuggestService.searchAlternatives`, [계약](../../contracts/purchase-suggest/README.md#대안-추천-받기)): 주 거래처 추천에서 사장님이 원할 때만 AI 가 대신 살 다른 상품을 최대 2개 찾는다 (단골 가게는 제휴 쇼핑몰, 쇼핑몰 주 거래처는 그 쇼핑몰의 다른 상품과 제휴 쇼핑몰). [발주 추천 받기]는 주 거래처 추천만 만든다 (대안이 필요 없는 품목에 쇼핑몰 검색 · AI 를 쓰지 않게).
    - 기준 = 최신 버전 · 검토 대기 · 보류 · 지금 그 품목 업무 키(재생성과 같다)이고 **주 거래처 줄만 있는 제안**이어야 한다: 단골 가게 제안(`MANUAL_SUPPLIER`, 단골 가게 줄) 또는 지정 상품 제안(`OK`, 지정 상품 하나). 대안이 이미 있으면(자동 대안 · 대안 추천 결과) 409 `이미 대안이 있는 추천이에요`. 품목의 주 거래처가 그 거래처가 아니게 됐거나 · 쇼핑몰 주 거래처의 지정 상품(`purchaseConfig.productRef`)이 기준의 `designated.productRef` 와 다르거나(추천 뒤 품목 수정에서 바꿈, 새로 발주 추천을 받는다) · 단골 가게인데 찾을 제휴몰이 없거나 · 같은 업무 키 작업이 진행 중이면 409.
    - 작업 `request_params` = `{ supplierId: 주 거래처, itemIds: [itemId], baseSuggestionId, alternatives: true }`, 입력 = `{ suggestionId, baseVersion }`. 맥락 · 상품 확인 · 검증은 주 거래처(단골 가게 · 쇼핑몰)를 받는다. 찾는 곳은 단골 가게면 제휴몰만(단골 가게 조회는 400), 쇼핑몰이면 그 쇼핑몰 + 제휴몰이다.
    - 작업이 도는 동안 기준 제안은 고치거나 승인할 수 없다 (같은 업무 키 작업 진행 중 409).
    - 저장: Python 은 대안 후보만 보낸다. Spring 이 기준 버전이 아직 최신 · 결정 전인지 다시 보고(아니면 409) 기준의 주 거래처 줄을 `C1`, 대안을 총액 순으로 `C2` · `C3` 로 매긴 새 버전(`REGENERATE_REQUESTED`, 부모 = 기준)을 만든다. 기준의 대안 아닌 줄이 하나가 아니거나 품목 · `designated` 가 다르면 409. 못 찾으면 새 버전 없이 작업이 `GENERATION_FAILED` 로 끝나고 기준 제안은 그대로다.
    - 예) 쿠팡 우유 지정 상품 P-1002(260,000원) 제안에서 [대안 추천 받기] → 쿠팡 P-3001(270,000원) · 새벽곳간 B-3101(253,000원) → 새 버전 `C1` P-1002 · `C2` 새벽곳간 · `C3` P-3001.

## 발주 추천안 검토 · 승인

사장님이 [발주 제안](#발주-제안)의 추천안을 고치고 · 다시 추천받고 · 후보 하나를 골라 승인 · 보류 · 반려한다 (구현-3-10 · 3-11 · 6-3 · 6-4, UF-12 5 ~ 6단계 · UF-19, #400 · #463). 쿠폰(#194 · #195 · #226)과 같은 공통 코드를 쓴다: 결정은 `ApprovalService.lockForDecision` · `record`, 수정은 `AgentSuggestionService.saveOwnerEdit`, 재생성은 `checkRegenerable`. 주소는 `/api/stores/{storeId}/purchase-orders/suggestions/{suggestionId}/…` 이고 모두 `checkOwner` 를 먼저 한다.

1. **결정** `POST …/decisions` `{ decision: APPROVED · ON_HOLD · REJECTED, reason, candidateId }` (이유 500자, 선택): 승인은 후보 번호(`candidateId`, payload `candidates[].candidateId`)가 필수다 (없으면 400, 추천안에 없는 번호도 400). 버전은 경로의 `suggestionId` 로 정해진다. 보류 · 반려는 후보를 보지 않는다. 새로 결정하면 201, 같은 결정을 다시 보내면 처음 결과 200 (후보 번호는 보지 않는다). 그 업무의 최신 버전 · 검토 대기 또는 보류만, 같은 업무 키에 승인 버전이 있거나 AI 재추천 중이면 409 (`lockForDecision`). 품목마다 후보 하나만 승인되므로 같은 품목의 중복 승인이 없다.
2. **승인 때 다시 보는 것**: payload 를 [발주 제안](#발주-제안) 7 의 모양으로 읽을 수 있어야 한다 (거래처 단위였던 예전 모양 · 후보 번호가 없거나 겹침 · 후보의 쇼핑몰이 하나로 정해지지 않으면 409). 고른 후보의 도착 예정일(`expectedArrival`)이 오늘(KST)보다 앞서면 409 (승인 범위 `deliverBy` 가 이미 지나 실제 주문이 반드시 범위 불일치로 실패한다. 오늘 도착은 승인한다). 후보의 거래처(`supplierId`)가 그대로 있고 `MANUAL` 이 아니어야 한다 (409). **단골 가게 줄**(상품 코드 없음)은 도착 예정일 · 상품을 보지 않고, 거래처가 그대로 있고 `MANUAL` 이어야 한다 (409). 품목이 이 매장에 있고 사용 중이어야 한다 (409). **상품은 다시 조회하지 않는다**: 가격 · 재고 · 판매자 · 도착일이 바뀐 것은 실제 주문이 주문 직전에 승인 범위와 대조해서 다르면 새 버전 → 재승인으로 처리한다. 필요량이 그사이 바뀌어도 막지 않는다 (사장님이 보고 정한 수량). 실패하면 결정도 남기지 않는다 (한 트랜잭션).
   - **등록 안 된 제휴몰 후보**(`mallKey`, `supplierId: null`)면 그 쇼핑몰 거래처를 찾거나 `DISCOVERED` 로 만든다 ([거래처 · 품목 구매 설정](#거래처--품목-구매-설정) 11). 설정에서 빠진 쇼핑몰이면 409. 승인이 실패하면 만든 거래처도 되돌린다. 응답의 `supplierCreated` = 이번 승인이 거래처를 새로 만들었는지 (화면이 쇼핑몰 연결을 안내한다).
3. **승인 범위** (`approval.approved_scope`, 고른 후보 하나. 실행기 명령을 만드는 재료. 칸은 다르다: 상품은 `productRef`(명령은 `productId`), `itemId` · `unitPrice` · `supplierId` 는 승인 범위에만 있다): `{ supplierId, mallKey, candidateId, items[{ itemId, productRef, optionId, sellerName, qty, unitPrice, deliverBy }], maxTotalAmount }`. `supplierId` = 실제로 주문할 거래처 (제휴몰이면 찾거나 만든 거래처), `mallKey` = 제휴몰 후보면 그 키 · 아니면 null. `items` 는 하나지만 목록으로 둔다 (여러 품목을 한 주문에 모으는 주문 대기와 같은 모양, #457 결정 6). `deliverBy` = 그 후보를 오늘 승인했을 때의 도착 예정일 = max(`expectedArrival`, 오늘 + 배송 기간), 배송 기간 = `expectedArrival` − 상품을 확인한 날(`checkedAt`, KST). 확인한 날보다 늦게 승인한 만큼 미룬다 (그대로 두면 [보내기 직전 대조](#발주-실행)가 늘 늦은 도착으로 막는다). 승인 발주의 도착 예정일도 이 값이다. `maxTotalAmount` = 후보 `totalAmount`(상품 + 배송비).
4. **승인 발주**: 고른 후보 거래처의 주문 방식에 따라 다르다. 실패하면 결정도 남기지 않는다 (한 트랜잭션).
   - **쇼핑몰(`BROWSER`)**: 그 쇼핑몰의 [주문 대기](#온라인-쇼핑몰-주문-대기--주문서)에 줄 하나로 더한다 (`PurchaseOrderService.addToQueue`, #464). 보내기 실행 요청은 만들지 않는다.
   - **단골 가게 줄**: 그 가게의 [단골 가게 주문 대기](#단골-가게-주문-대기--결과-입력)에 줄 하나로 더한다. 실행 요청은 만들지 않는다. 승인 범위 `items[]` 의 상품 코드 · 옵션 · 판매자 · `deliverBy` 는 null, `unitPrice` · `maxTotalAmount` 는 예상 값(없으면 null). 줄 도착 예정일 = 오늘 + 거래처 배송 기간.
   - **연동 거래처(`API`, 쓰지 않음 #552)** (`PurchaseOrderService.createApproved`): 승인 하나에 발주 하나다. `purchase_order` 를 `READY_TO_SEND` · 결제 `PENDING` · `order_method` = 그 거래처 주문 방식 · `approval_id` · `workflow_key` = 추천안 업무 키로 만든다 (UNIQUE → 승인 하나에 발주 하나). 소계 = `qty` × `unitPrice`, 배송비 = 후보 배송비, 주문 시각은 보낼 때([발주 실행](#발주-실행)) 정한다. 줄 하나: `quantity` = `qty`, `units_per_order` · `unit_price` · `product_name` · `product_ref`, `product_options` = `{ optionId }`(옵션 없으면 null), `purchase_unit` = 품목 구매 단위(없으면 `개`). 끝나지 않은 발주라 바로 [입고 예정](#발주-필요량)에 들어간다 (다시 추천받아도 같은 양이 또 나오지 않는다. 주문이 들어가지 않은 것이 확실하면 [발주 실행](#발주-실행)이 발주를 취소해 빠진다). 승인과 같은 트랜잭션에서 보내기 실행 요청도 만든다 ([발주 실행](#발주-실행) 1).
   - 같은 결정을 다시 보내면 연동 거래처는 업무 키 발주, 쇼핑몰은 그 승인의 주문 대기 줄이 있는 발주를 돌려준다.
5. **수정** `POST …/edits` `{ candidates[{ candidateId, qty }], reason, reasonText }`: 보낸 후보만 남기고 수량을 바꾼 새 버전(`OWNER_EDITED` · `PENDING`, 부모 = 고친 버전)을 201 로 준다. 이전 결정 전 버전은 `SUPERSEDED`.
   - 상품 · 쇼핑몰은 바꿀 수 없다 (다시 조회해야 해서 재생성으로). 상품 · 가격 · 배송비 · 도착일 · 후보 번호는 그대로, 줄 금액 · 총액은 서버가 다시 계산하고 총액 순으로 다시 놓는다 (첫 후보 = 가장 싼 후보). 대안 추천 받기 버전(`OWNER_REQUESTED` 대안이 있음)은 주 거래처 줄을 맨 앞에 두고 대안만 총액 순으로 놓는다 (#615). 수량 = ⌈필요량 ÷ 상품 1개 양⌉ 규칙은 보지 않는다.
   - 요약: 단골 가게 줄만 남은 제안은 고친 수량 · 금액으로 다시 만든다 ("○○에 5팩 주문 (예상 …원)"). 가게 이름 · 구매 단위는 지금 품목 정보에서 읽고, 품목이 사용 중지됐거나 주 거래처가 그 단골 가게(`MANUAL`)가 아니거나 상품 1개 양(`packSize`)이 제안 때와 다르면 요약을 비운다. 그 밖의 제안은 AI 요약(대안 개수 · 가장 싼 대안)이라, 수정으로 대안 개수나 가장 싼 대안의 가게(쇼핑몰)가 바뀌면 요약을 비우고 아니면 그대로 둔다.
   - 400: 추천안에 없는 후보 · 같은 후보 두 번 · 바뀐 것 없음 · 후보 0개 · 수량 1 미만 · `OTHER` 인데 `reasonText` 없음. 409: 최신 · 검토 대기 · 보류가 아님, AI 재추천 중, 같은 업무에 승인 버전 있음, 예전 모양 payload.
   - 이유 `reason`: `RECIPE_USAGE`(레시피 사용량) · `STOCK_SITUATION`(재고 상황) · `SUPPLIER`(발주처) · `OTHER`(기타). `change_reason` = `코드` 또는 `코드: 설명`(설명 400자). 구현-6-9 보정 재료다.
   - `evidence` 는 AI 근거(`need` · `dropped` · `validation`)를 그대로 두고 `ownerEdit = { baseSuggestionId, removedCandidateIds, changed[{ candidateId, fromQty, toQty }] }` 를 더한다. 제목은 그대로 둔다 (요약은 위 규칙).
6. **재생성** `POST …/regenerations` (본문 없음): 그 추천안의 품목(`payload.itemId`) · 주 거래처(`designated.supplierId`)로 [발주 제안](#발주-제안) 작업을 **같은 업무 키**로 다시 시작한다 (202). `request_params` 에 `baseSuggestionId` 가 더 들어가고, 저장되면 새 버전은 `REGENERATE_REQUESTED` · 부모 = 이 추천안이다. 최신 · 검토 대기 · 보완 필요 · 보류가 아니거나, 지금 그 품목 업무 키(마지막 결정 이후)가 아니거나, 예전 모양 payload 거나, AI 작업이 진행 중이면 409. 작업을 시작하기 전에 맥락(`PurchasePlanService.context`)을 먼저 확인해, 거래처가 없어졌거나 `MANUAL` 로 바뀌었거나 품목의 주 거래처가 바뀌었거나 사용 중지됐으면 409 로 바로 알린다.
7. 예) 데모 매장 1 우유 추천안(주 거래처 새벽곳간, 후보 `C1` 새벽곳간 무항생제 우유 1L 90개 = 244,200원) → 75개로 수정(`STOCK_SITUATION`) → 새 버전 204,000원(75 × 2,680 + 배송 3,000) → `C1` 승인 → 새벽곳간 주문 대기에 우유 75개 줄로 들어간다. 거래처로 등록하지 않은 제휴몰 후보(`C1` 한바구니)를 승인하면 거래처 "한바구니"(`DISCOVERED` · `BROWSER`)가 생기고 한바구니 주문 대기에 줄로 들어간다.

## 발주 실행

[승인](#발주-추천안-검토--승인)한 발주를 거래처에 **승인 범위 안에서 한 번만** 보내고 결과를 남긴다 (구현-3-11 · 6-5 · 6-6, UF-13 · UF-20, #408). 쿠폰 POS 반영과 같이 실행 기록은 에이전트 · 승인(`ApprovalService`), 보내기 · 결과 해석은 발주(`PurchaseOrderSendService`)가 맡는다. 이 절은 연동 거래처(`API`) 보내기다. 🚨 오프라인 거래처는 API 연동을 하지 않기로 해서(#552) 이 절의 코드는 쓰지 않고 남아 있다 (제거는 #553). 쇼핑몰(`BROWSER`)은 [온라인 쇼핑몰 주문 대기 · 주문서](#온라인-쇼핑몰-주문-대기--주문서)로, 단골 가게(`MANUAL`)는 [단골 가게 주문 대기 · 결과 입력](#단골-가게-주문-대기--결과-입력)으로 한다.

1. **실행 요청**: 연동 거래처(`API`) 승인과 같은 트랜잭션에서 `execution`(`PURCHASE_ORDER_SEND` · `PENDING`, `purchase_order_id`, 키 `PURCHASE_ORDER_SEND:{추천안 업무 키}`)을 만든다. 발주 하나에 키 하나라 같은 발주를 두 번 보내지 않는다. `request_body` = `{ purchaseOrderId, orderMethod, supplierId, items[{ itemId, sku, optionId, qty, sellerName, unitPrice, shippingFee, deliverBy }], maxTotalAmount }` (보낼 줄 + 직전에 대조할 승인 범위. 품목 단위 승인(#463)이라 지금 줄은 하나다). 작업은 `orderMethod` 로 고른다 (발주 표를 직접 읽지 않는다). 사장님이 따로 "보내기"를 누르지 않는다 (승인 = 보내도 된다는 결정).
2. **작업**: `PurchaseOrderSendJob` 이 1분마다(45초, `app.purchase.send-job-enabled`) 한 회차에 보내기 · 확인을 각각 최대 20건 한다. **한 건씩** 잡아(`RUNNING` 커밋) 바로 처리하고, 회차를 시작한 지 8분이 지나면 더 잡지 않는다 (작업 잠금 12분 안). 결과는 다른 트랜잭션에서 실행을 잠근 뒤 아직 `RUNNING` · `CHECKING` 일 때만 발주와 함께 바꾼다. 외부 호출 동안 DB 를 잠그지 않는다.
   - 잠금 순서는 어디서나 **실행 → 발주** 다 (보내기 · 결과 확인 · 발주 취소 · 사장님 결과 정하기). 상태를 보고 바꾸는 호출은 실행을 처음부터 잠그며 읽는다 (`lockLatestPurchaseOrderSend`).
3. **보내기 직전 대조** (`execution.scope_check` = `{ checkedAt, valid, issues[{ code, itemId, sku, message }] }`): 거래처의 지금 상품 목록과 실행 요청을 비교한다.

   | 코드 | 뜻 |
   |---|---|
   | `PRODUCT_NOT_FOUND` · `OUT_OF_STOCK` | 상품이 없어졌거나 품절 |
   | `SELLER_CHANGED` | 판매자(거래처 이름, 앞뒤 공백 무시)가 다름 |
   | `PRICE_INCREASED` | 단가가 올랐거나 모름 (내린 것은 괜찮다) |
   | `ARRIVAL_LATE` | 도착 예정일(오늘 + 배송 기간)이 승인한 `deliverBy` 보다 늦거나 모름 |
   | `TOTAL_EXCEEDED` | 지금 값으로 계산한 총액(줄 금액 + 줄 배송비)이 `maxTotalAmount` 를 넘음 |

   - 다르면 **보내지 않는다**: 실행 `FAILED`(다시 보내도 같다) · 발주 `CANCELED`(입고 예정에서 빠짐)를 한 트랜잭션에서 하고, 승인한 사장님 이름으로 같은 품목의 [발주 추천](#발주-제안)을 다시 시작한다 → 새 추천안 → 다시 승인. 다시 시작하지 못해도 취소는 그대로다.
   - 거래처 상품 목록을 못 읽으면 보내지 않고 다시 보낼 수 있는 `FAILED` (발주는 `READY_TO_SEND` 그대로).
4. **보내기**: `POST /orders`(헤더 `Idempotency-Key` = 실행 키, 본문 `{ items[{ sku, qty }] }`). 🚨 한계: 거래처 서버 주소가 하나(`SUPPLIER_BASE_URL`)라 거래처 행과 서버를 아직 잇지 않는다 (#388, [발주 제안](#발주-제안) 4 와 같다).

   | 거래처 응답 | 실행 | 발주 · 줄 |
   |---|---|---|
   | 접수(`ACCEPTED`) | `SUCCEEDED` · `external_ref` = 거래처 주문번호 | `ACCEPTED` · `ordered_at` = 처음 보낸 시각 · `external_order_ref` · 도착 예정일(알려 주면), 줄 `ACCEPTED` |
   | 일부 접수(`PARTIALLY_ACCEPTED`) | `PARTIALLY_SUCCEEDED` · `result_summary` = `{ supplierOrderId, acceptedSkus, rejected[{ sku, reason }], expectedArrival }` | `ACCEPTED`, 거절된 줄 `REJECTED`(입고 예정에서 빠짐 · `close_reason` = `거래처 거절: 사유`). 하나도 접수되지 않았으면 품절과 같다 |
   | 품절(409 `OUT_OF_STOCK`) | `FAILED`(다시 보내도 같다) | 취소 + 발주 추천 다시 시작 (3 과 같다) |
   | 429 요청 과다 | 다시 보낼 수 있는 `FAILED` | `READY_TO_SEND` 그대로 (`sending/retries`) |
   | 그 밖의 거절(4xx) | `FAILED`(다시 보내도 같다) | `READY_TO_SEND` 그대로. 사장님이 거래처에 확인하거나 취소한다 |
   | 시간 초과(`app.external.read-timeout`) · 408 · 연결 끊김 · 5xx · 읽을 수 없는 응답 | `CHECKING` | `NEEDS_CHECK` (입고 예정에 남는다) |

   - 접수를 반영하려는데 발주가 보내기 전 · 결과 불명이 아니면(예: 결과 확인 중에 입고 확정) 실행 · 발주를 둘 다 되돌리고 실행을 `CHECKING` 으로 두어 사장님이 결과를 정하게 한다 (실행만 성공으로 남기지 않는다).

   - 실패한 줄 · 부분 성공 뒤 남은 수량을 **자동으로 다시 주문하지 않는다**. 다음 필요량 계산 · 발주 추천에서 다시 잡힌다.
   - 결제 확인 수단이 없어 결제 상태는 `PENDING` 그대로 둔다 ([주문 · 결제 · 입고 결과](#주문--결제--입고-결과)).
5. **결과 확인** (`CHECKING`): 1분 간격으로 같은 키로 거래처에 찾는다(`GET /orders?idempotencyKey=`). 찾으면 4 의 접수 · 일부 접수처럼 반영한다. 못 찾거나 조회가 실패하면 **다시 보내지 않고** 다음 회차에 또 찾는다. 10번 찾아도 모르면 자동 확인을 멈추고 "거래처에 직접 확인" 안내를 한다 (`needsOwnerCheck`). 보내는 중 서버가 멈춰 15분 넘게 `RUNNING` 인 실행도 실패가 아니라 `CHECKING` 이다 (주문이 나갔을 수 있다).
6. **화면 API** (`/api/stores/{storeId}/purchase-orders/{purchaseOrderId}/sending…`, 모두 `checkOwner` 먼저):

   | API | 동작 |
   |---|---|
   | `GET …/sending` | 보내기 상태: 발주 상태 · 실행 상태 · 안내 · 거래처 주문번호 · 조회 횟수 · `retryable` · `needsOwnerCheck` · `scopeCheck` · `result`. 승인 발주가 아니면 404 |
   | `POST …/sending/retries` (202) | 다시 보내 볼 만한 `FAILED`(상품 목록을 못 읽음 등)만 같은 실행 · 같은 키로 `PENDING`. 보내기 전 발주가 아니거나 그런 실패가 아니면 409 |
   | `POST …/sending/rechecks` (202) | `CHECKING` 의 조회 횟수를 0 으로 (자동 확인을 처음부터, "직접 확인" 안내도 되돌림). 아니면 409 |
   | `POST …/sending/resolution` `{ ordered, externalOrderRef }` | `CHECKING` 을 사장님이 거래처에 확인한 결과로 끝낸다 → 실행 `MANUALLY_CLOSED`. 주문됨 → 발주 `REQUESTED`(외부 주문번호), 안 됨 → 발주 취소. 아니면 409 |

7. **발주 취소**([직접 발주 · 입고 확정](#직접-발주--입고-확정))와의 관계: 취소는 실행을 먼저 잠근다. 보내기 전(`READY_TO_SEND`) 승인 발주를 취소하면 실행을 다시 보내지 않는 `FAILED` 로 멈춘다. 보내는 중(`RUNNING`) · 결과 확인 중(`CHECKING`)이면 409. 이미 끝난 전송은 실행을 바꾸지 않고 발주 상태로 판단한다 (보낸 주문은 400).
9. 🚨 이 기능 전에 승인된 `READY_TO_SEND` 발주(#400 머지 뒤 ~ #411 머지 전)는 실행 요청이 없어 보내지 않는다 (`GET …/sending` 404). 그런 발주는 취소한 뒤 다시 추천 · 승인한다. #464 전에 쇼핑몰 후보를 승인해 만든 발주(승인 하나 = 발주 하나, `approval_id` 있음)는 주문 대기에 들어가지 않고, 그때 만든 `PENDING` 실행 요청은 마이그레이션이 다시 보내지 않는 `FAILED` 로 닫았다. 이것도 취소한 뒤 다시 추천 · 승인한다.
8. 예) 승인 → 1분 안에 보내기 직전 대조 통과 → 거래처 접수 `SO-1` → 발주 `ACCEPTED` · 우유 입고 예정 90,000ml 그대로 → 도착하면 [입고 확정](#직접-발주--입고-확정).

### 온라인 쇼핑몰 주문 대기 · 주문서

> #457 에서 정한 규칙이다. 주문 대기 · 품목 빼기(1 · 3)는 #464, [주문서 만들기] · 결과 · 결제 · 만료(2 · 4 ~ 8)의 Spring 쪽은 #408 이다 (`PurchaseCheckoutService` · `PurchaseCheckoutResultService` · `PurchaseCheckoutJob`). 주문서 AI 작업은 #40, 브라우저 조작은 #461, 실행기는 #462 에서 만든다. 실제 실행기 · 데모 쇼핑몰로 끝까지 확인하는 것은 #462 · #516 · #482 · #467 · #40 뒤다. 주문 상대는 데모 쇼핑몰이다 ([아키텍처](architecture.md#시스템별-역할)).

제안 · 승인은 품목 단위지만 장바구니 · 주문서 · 주문번호는 쇼핑몰 단위다. 그래서 승인한 품목을 우리 서비스 안에서 쇼핑몰별로 모았다가 주문서 하나로 보낸다. 실행기와 AI 는 결제하지 않는다.

1. **주문 대기**: 온라인 쇼핑몰(`BROWSER`) 거래처의 승인한 품목을 쇼핑몰별로 모은 보내기 전 발주다. 주문 대기에 들어가는 순간부터 입고 예정으로 센다 (같은 부족분으로 또 제안이 생기지 않게).
   - **모양**: 발주 하나(`BROWSER` · `READY_TO_SEND` · 결제 `PENDING` · 발주의 `approval_id` = NULL, `workflow_key` = `purchase:queue:store:{매장}:supplier:{거래처}:{만든 시각 ms}`)에 승인마다 줄 하나(`purchase_order_item.approval_id` = 그 승인, `shipping_fee` = 그 후보를 따로 샀을 때의 배송비). 줄의 나머지 칸은 [승인 발주](#발주-추천안-검토--승인) 4 의 줄과 같다.
   - **하나만**: 매장 · 쇼핑몰 거래처마다 열린 주문 대기는 하나다 (부분 UNIQUE `uq_purchase_order_open_queue`). 승인은 그 매장 · 거래처 주문 대기 잠금 → 발주 행 순서로 잠그고 찾거나 만든다 (두 품목을 동시에 승인해도 하나). 승인 하나에 줄 하나다 (부분 UNIQUE `uq_purchase_order_item_approval`).
   - **금액**: 상품 금액(`subtotal`) = Σ 줄 금액(수량 × 단가), 배송비 = Σ 줄 배송비, 총액 = 둘의 합 = 금액 상한. 도착 예정일 = 더한 줄 중 가장 늦은 날. 줄을 더하거나 뺄 때마다 남은 줄로 다시 정한다.
   - **조회** `GET /api/stores/{storeId}/purchase-orders/queues` (`checkOwner` 먼저): 먼저 만든 순으로 `[{ purchaseOrderId, supplierId, supplierName, mallKey, lines[{ lineId, approvalId, itemId, itemName, unit, productName, productRef, optionId, qty, unitsPerOrder, unitPrice, shippingFee, lineAmount }], itemsAmount, shippingFee, maxTotalAmount, expectedArrival, createdAt }]`. 뺀 줄은 넣지 않는다. 없으면 빈 목록.
2. **[주문서 만들기]** `POST /api/stores/{storeId}/purchase-orders/{purchaseOrderId}/checkouts` (본문 없음, `checkOwner` 먼저): 사장님이 그 쇼핑몰의 주문 대기에서 누르거나, 발주 제안에서 [바로 주문하기] · 한 번에 주문하기의 [N개 승인하고 주문서 만들기]로 승인할 때 화면이 승인에 이어 부른다 ([프론트 규칙](frontend.md#재고-화면-발주-입구-584)). 누르지 않으면 보내지 않는다. 주문 대기 하나가 주문서 하나가 된다.
   - 실행기 주소(`EXECUTOR_BASE_URL`)가 비면 아무것도 바꾸지 않고 503 `EXECUTOR_NOT_CONFIGURED` 다 (받아 두면 발주가 `REQUESTED` 로 빠져 명령 만료 + 10분 뒤에야 돌아온다).
   - 한 트랜잭션(발주 행 잠금)에서: 진행 중인 주문서(만드는 중 · 결제 기다림)가 있으면 그 발주를 200 으로 돌려준다 (두 번 눌러도 하나). 그 쇼핑몰 연결이 `CONNECTED` 가 아니면 409 `MALL_AUTH_REQUIRED`. 주문 대기(`BROWSER` · `READY_TO_SEND`)가 아니거나 줄이 없으면 409. 줄마다 승인 범위와 상품 · 옵션 · 수량 · 단가가 같아야 하고(다르면 409), 승인 범위 `deliverBy` 가 오늘(KST)보다 앞이면 409, 옵션 번호 · 이름(`product_options.optionName`, [발주 제안](#발주-제안) 7 저장 때 채움)이 없으면 409 다 (`PurchaseOrderService.beginCheckout`).
   - 통과하면 발주를 `REQUESTED` 로 바꾸고(열린 주문 대기에서 빠져 그사이 승인은 새 주문 대기로 간다), 실행 기록 `execution`(`PURCHASE_CHECKOUT` · `RUNNING`, 키 `PURCHASE_CHECKOUT:{발주}:{몇 번째 주문서}`, `approval_id` = 줄 번호가 가장 작은 줄의 승인, `request_body` = 줄마다 `{ lineId, itemId, approvalId, productId, optionId, optionName, qty, sellerName, deliverBy }` + `memberId` · `mallKey` · `maxTotalAmount`)과 `CREATE_CHECKOUT` 명령 · 명령 전용 토큰을 만든다. 커밋 뒤 실행기에 보낸다 (7). 응답 201 은 발주 상세 (`checkout.state = CREATING`).
   - 금액 상한(`maxTotalAmount`)은 주문 대기에 모인 후보 금액(각자 단독 배송비 포함)의 합이다. 같이 사면 배송비가 줄기만 하므로 정상 주문을 막지 않는다.
3. **품목 빼기** `POST /api/stores/{storeId}/purchase-orders/{purchaseOrderId}/lines/{lineId}/removal` (본문 없음, `checkOwner` 먼저): [주문서 만들기] 전(주문 대기)에만 뺄 수 있다. 줄을 `CLOSED_REMAINING`(`close_reason` = "주문 대기에서 뺌")으로 닫아 입고 예정에서 빼고 금액을 다시 정한다 (도착 예정일은 그대로). 마지막 줄을 빼면 발주를 취소한다. 응답은 발주 상세.
   - 이미 뺀 줄이면 그대로 200. 주문 대기가 아닌 발주(직접 발주 · 연동 거래처 발주 · 주문서를 만든 뒤 · 결과를 입력한 단골 가게 발주) · 끝난 줄 409, 없거나 다른 매장 발주 · 다른 발주의 줄 404.
   - 승인 기록은 바꾸지 않는다 (추천안은 `APPROVED` 그대로). 사장님은 다시 "발주 신청"을 할 수 있다 (업무 키가 마지막 결정 번호로 바뀌어 새 추천이 된다).
   - 주문 대기 전체를 버리려면 [발주 취소](#직접-발주--입고-확정)를 쓴다.
4. **결과와 발주 상태** (새 상태 값 · 새 칸은 없다):

   `REQUESTED` 는 "주문서를 만드는 중"과 "결제 기다림" 둘 다이고, 주문서 정보(`execution.result_summary`)가 있는지로 나눈다. 결과 반영은 `PurchaseCheckoutResultService` 가 실행 행을 잠근 뒤 같은 트랜잭션에서 발주를 바꾼다 (잠금 순서 실행 → 발주).

   | 실행기 결과 | 실행 | 발주 `status` | 기록 · 그 뒤 |
   |---|---|---|---|
   | 주문서 만듦 (`SUCCEEDED`) | `SUCCEEDED`, `external_ref` = `checkoutId` | `REQUESTED` | Spring 이 한 번 더 대조한다 (총액 ≤ 상한, 품목이 명령 안의 상품 · 옵션 · 수량, 담긴 품목 1개 이상, 링크가 http(s)이고 그 제휴몰 주소(`base-url`)와 출처가 같음). 어긋나면 범위 불일치와 같이 처리. 주문서(`checkoutId` · `checkoutUrl` · `checkoutExpiresAt` · `totalAmount` · `shippingFee` · `items`)는 `result_summary`, 결제 상태는 `runtime_context.payment.state = AWAITING`. 빠진 줄(`EXCLUDED`)은 `CLOSED_REMAINING`("품절로 주문서에서 빠짐")으로 닫고 금액을 다시 정한 뒤 그 품목의 발주 제안을 다시 시작한다 |
   | 승인 범위와 다름 (`SCOPE_MISMATCH`) | `FAILED` | `CANCELED` (줄 닫음) | 링크를 보내지 않는다. 어느 줄이 문제인지 결과에 없어 주문서의 모든 품목 발주 제안을 다시 시작한다 (새로 승인받는다) |
   | 로그인 필요 (`NEEDS_AUTH`) | `FAILED` | `READY_TO_SEND` (되돌림, 6) | 쇼핑몰 연결을 `EXPIRED` 로 (`markExpired`, 명령 발급 시각 + 1초 기준). 사장님이 다시 연결한 뒤 [주문서 만들기]를 다시 누른다 (작업을 이어 가지 않는다) |
   | 그 밖 실패 (`LOOKUP_ERROR` · `PRODUCT_NOT_FOUND` · `STEP_LIMIT` · `EXPIRED`) · 실행기가 명령을 400 · 401 로 거절 | `FAILED` | `READY_TO_SEND` (되돌림, 6) | 안내 문구는 `error_msg` |

   - 결과가 오면 그 명령의 주문서 AI 작업(`PURCHASE_EXECUTE`)이 진행 중이면 닫는다 (성공이면 `SUCCEEDED`, 아니면 `FAILED`).
   - "결제만 남았어요" 알림(푸시)은 알림 기능이 없어 아직 보내지 않는다. 🚨 가정: 그 전까지 결제 화면(24-4)이 결제만 남은 주문서를 보여 준다 (8).

5. **결제**: 사장님이 링크를 열어 **쇼핑몰 화면에서** 결제한다. 쇼핑몰은 쇼핑몰 연결 때 등록한 돌아갈 주소(`{화면}/orders/checkout/return`)에 `?checkoutId=` 를 붙여 돌려보낸다 (데모 쇼핑몰 결제 완료 화면, #482). 그 값은 주문서를 찾는 데만 쓰고 결제 완료로 믿지 않는다.
   - **결제 확인** `POST /api/stores/{storeId}/purchase-orders/payment-checks` `{ checkoutId }` (`checkOwner` 먼저): 이 매장의 주문서가 아니면 404. 결제 기다림이고 결과를 기다리는 `LIST_ORDERS` 가 없을 때만 `LIST_ORDERS`(`orderedFrom` = 주문서 실행을 만든 시각)를 보낸다. 응답 202 는 발주 상세.
   - `LIST_ORDERS` 결과에서 `checkoutId` 가 같고 `paymentStatus = PAID` 인 주문이 있으면 결제 `PAID` · `paid_amount` · `paid_at`(결과 `finishedAt`) · `external_order_ref`(주문번호) · `ordered_at` 을 기록한다 (`markCheckoutPaid`, `REQUESTED` · 미결제일 때만). 발주 `status` 는 `REQUESTED` 그대로다 (입고는 [입고 확정](#직접-발주--입고-확정)). 로그인 필요면 연결을 만료로 두고 재연결을 안내한다 (결제 기다림은 그대로).
   - 확인하는 때: 돌아오기 화면 · 결제 화면의 [결제 확인], 주문서 만료 직후 (6). 사장님이 발주 화면을 열 때 확인하는 것은 아직 없다.
6. **만료**: 결제하지 않고 주문서가 만료되면 30초 작업(7)이 마지막으로 `LIST_ORDERS` 를 보낸다 (`payment.finalCheck`). 결제가 확인되면 5 와 같다. 주문 내역을 읽었는데 그 결제가 없으면 발주를 주문 대기로 되돌리고 `payment.state = EXPIRED` 다. 주문 내역을 읽지 못했으면(조회 오류 · 로그인 필요 · 명령 만료) 결제됐을 수 있어(되돌린 뒤 다시 주문서를 만들면 두 번 결제된다) 3번까지 다시 확인하고(`payment.finalCheckFailures`), 그래도 못 읽으면 되돌린다. 다시 확인은 마지막 확인(`payment.lastCheckedAt`) 10분 뒤에 보낸다 (실행기는 조회 오류 · 로그인 필요를 바로 답한다 → 사장님이 쇼핑몰을 다시 연결할 시간을 둔다). 사장님이 [주문서 만들기]를 다시 누를 수 있다.
   - **되돌리기** (`PurchaseOrderService.reopenQueue`, 주문서를 만들지 못했을 때도 같다): 그 쇼핑몰에 열린 주문 대기가 없으면 발주를 `READY_TO_SEND` 로, 있으면(그사이 새 승인) 남은 줄을 그 주문 대기로 옮기고 두 발주의 금액 · 도착 예정일을 다시 정한 뒤 되돌리는 발주는 `CANCELED` 다 (열린 주문 대기는 하나, 1). `REQUESTED` 가 아니거나 결제된 발주는 되돌리지 않는다. 입고 예정은 그대로 이어진다.
7. **명령 주고받기** ([실행기 계약 주고받기](../../contracts/executor/README.md#주고받기)): 명령 기록은 그 주문서 실행의 `runtime_context.commands[]` 에 둔다 ([DB 규칙](db.md#발주--결제--제안--실행)).
   - **보내기** (`PurchaseExecutorClient`, `POST {app.purchase.executor-base-url}/commands`, 헤더 `X-Command-Token`): 커밋 뒤 트랜잭션 밖에서 보낸다. 202 받음 · 400 · 401 거절(그 명령 실패) · 그 밖(연결 실패 · 5xx · 409 `EXECUTOR_BUSY`)은 다시 보낼 차례. 실행기 주소(`EXECUTOR_BASE_URL`)가 비면 보내지 않고 다시 보낼 차례로 둔다 (새 주문서는 2 에서 503 으로 막는다). `CREATE_CHECKOUT` 이 202 면 주문서 AI 작업을 시작한다 (`AgentJobStartService.startPurchaseExecute`, [주문서 AI 작업 계약](../../contracts/purchase-execute/README.md)).
   - **결과 받기** `POST /executor/commands/{commandId}/result` (명령 전용 토큰): 반영하면 200 (같은 결과 재전송도 200), 모양 · 명령 불일치 400 `VALIDATION_ERROR` (주문서 `data` 는 `checkoutId` 문자열 · `checkoutExpiresAt` 시각 · 금액 JSON 정수 · 품목 줄 객체, 주문 내역은 `orders` 객체 목록까지 본다), 이미 다른 결과 409 `RESULT_CONFLICT`. 결과를 남기면 명령에 "결과 받음"을 표시해 그 뒤 mall-session 은 409 `COMMAND_FINISHED` 다.
   - **AI 워커 토큰** `GET /internal/ai-jobs/{jobId}/commands/{commandId}/token`: 진행 중인 주문서 작업의 명령이면 명령 본문 + 실행기가 받은 것과 같은 토큰(실행기는 그 토큰으로만 브라우저 도구를 연다), 아니면 404, 결과를 받았으면 409 `COMMAND_FINISHED`. 응답 `expiresAt` 은 토큰 만료(명령 `expiresAt` + 10분)다. 그래서 토큰 원문은 Redis `purchase:command:{commandId}:secret` 에 암호문(`CREDENTIAL_ENCRYPTION_KEY`)으로 둔다. 다시 보낼 때도 같은 토큰이다.
   - **30초 작업** (`PurchaseCheckoutJob`, `app.purchase.checkout-job-enabled`): 만드는 중 · 결제 기다림 실행을 최대 20건씩 본다. 못 보낸 명령을 `expiresAt` 전까지 다시 보내고, 받았는데 결과 없이 `expiresAt` 1분 전이면 같은 명령을 한 번 더, 받은 주문서 명령에 AI 작업이 없으면 시작, 결과 없이 `expiresAt` + 10분(토큰 끝)이 지나면 그 명령을 `FAILED` · `EXPIRED` 로 기록해 결과와 같이 처리, 주문서가 만료되면 6 을 한다. 명령 `expiresAt` 은 `CREATE_CHECKOUT` 10분 · `LIST_ORDERS` 5분이다.
8. **화면이 읽는 것**: 발주 상세(`GET …/purchase-orders/{id}`)에 `checkout`(마지막 주문서, 없으면 null) · `paidAmount` · `paidAt` 이 있다. `checkout` = `{ state, checkoutId, checkoutUrl, checkoutExpiresAt, totalAmount, shippingFee, excludedItems[{ itemId, itemName, reason }], message }`, `state` = `CREATING` · `AWAITING_PAYMENT` · `CHECKING_PAYMENT` · `PAID` · `FAILED`(만들지 못했거나 결제 없이 만료되어 주문 대기로 돌아감, `message` 에 안내). 결제만 남은 주문서 목록은 `GET …/purchase-orders/checkouts` (결제 확인 전 · 만료 전, 최근 것부터). 발주 목록(`GET …/purchase-orders`)은 줄마다 `checkoutState`(주문서를 만든 쇼핑몰 발주 `BROWSER` · `REQUESTED` 만, 위 `state` 값) · `sendStatus`(보내기 전 API 거래처 발주 `API` · `READY_TO_SEND` 만, 보내기 실행 상태)를 함께 준다. 해당하지 않으면 null 이다. 서비스 계약 `getOrders` 는 두 칸을 채우지 않는다 (컨트롤러가 붙인다).

### 단골 가게 주문 대기 · 결과 입력

> #423 · #552 에서 정한 규칙이다. 단골 가게(`MANUAL`)는 오프라인 가게라 앱이 주문을 보내지 않는다. 사장님이 가게에 전화 · 문자로 주문하고 실제 결과를 입력한다.

1. **주문 대기**: 단골 가게 줄 승인은 그 가게의 주문 대기(`MANUAL` · `READY_TO_SEND` · 결제 `PENDING` · 발주 `approval_id` NULL)에 줄로 모인다. 모양 · 잠금 · 하나만 · 금액 · 품목 빼기 · 발주 취소는 [온라인 쇼핑몰 주문 대기](#온라인-쇼핑몰-주문-대기--주문서) 1 · 3 과 같다 (부분 UNIQUE `uq_purchase_order_open_queue` 가 `BROWSER` · `MANUAL` 둘 다). 주문 대기에 들어가는 순간부터 입고 예정으로 센다.
   - 단가를 모르는 줄이 하나라도 있으면 상품 금액 · 총액이 null 이다. 조회(`GET …/purchase-orders/queues`)는 `orderMethod`(`BROWSER` · `MANUAL`) · `supplierContact`(단골 가게 연락처, 쇼핑몰은 null) · `pricedAmount`(단가를 아는 줄만 더한 금액)를 함께 주고, 줄마다 구매 단위(`purchaseUnit`)를 준다. 연락처는 화면에만 쓴다 (AI 입력 · 로그에 넣지 않는다).
   - [주문서 만들기]는 쇼핑몰 주문 대기만이다 (단골 가게는 409). 결과를 입력하기 전에는 입고 확정을 받지 않는다 (409, 단가가 없을 수 있다).
2. **결과 입력** `POST /api/stores/{storeId}/purchase-orders/{purchaseOrderId}/manual-result` `{ items[{ purchaseOrderItemId, qty, unitPrice }], shippingFee, orderedAt }` (`checkOwner` 먼저, `PurchaseOrderService.recordManualResult`): 연락해서 실제로 주문한 내용을 넣으면 발주 `REQUESTED` · 결제 `UNKNOWN` 이 된다 (직접 발주와 같다. 확인 없이 `PAID` 금지). 응답은 발주 상세.
   - 단골 가게 주문 대기만 받는다 (아니면 409). **주문 대기에 남은 줄을 모두 보낸다**: 빠진 줄 · 이 발주에 없는 줄 · 같은 줄 두 번은 400 (화면 오류로 빠진 줄과 일부러 안 산 줄을 서버가 구분할 수 없어서).
   - 수량은 구매 단위(팩)다. 승인 수량과 달라도 받는다 (가게 사정). 승인 범위(`approved_scope`)는 고치지 않는다. `qty > 0` 이면 단가가 필요하다 (400).
   - `qty: 0` = 주문 안 함: 수량은 승인 값 그대로 두고(`quantity > 0` 제약) 줄을 `CLOSED_REMAINING`(`close_reason` = "주문 안 함")으로 닫아 입고 예정 · 금액에서 뺀다. 모두 0 이면 400 이고 [발주 취소](#직접-발주--입고-확정)로 안내한다. 승인에 없던 품목을 더 샀으면 직접 발주로 따로 등록한다.
   - 금액은 서버가 다시 계산한다: 줄 금액 = 수량 × 단가, 상품 금액 = 주문한 줄 합, 총액 = 상품 금액 + 배송비. 주문 시각이 없으면 지금, 미래면 400.
   - 결과를 입력한 발주에 같은 내용을 다시 보내면 바꾸지 않고 지금 상태를 200 으로 준다 (응답 유실 후 재시도). 내용이 다르면 409. 🚨 `Idempotency-Key` 를 저장할 칸이 없어 같은 내용인지로 본다.
3. **결과 미입력**: 입력하기 전에는 결과를 비워 둔다. 입고 예정은 유지하고 서버가 자동으로 취소하지 않는다. 주문하지 않기로 했으면 사장님이 발주 취소를 쓴다. 주문 대기를 만든 지(`createdAt`) 24시간이 지나도 결과가 없으면 화면이 주문 대기 카드 · 발주 제안 요약에 "결과 미입력"을 보여 준다 (#457 결정 15, 서버 칸 없음). 입력 알림 발송은 [현재 범위 밖](#현재-범위-밖)이다.
4. **지난 단가** (`lastUnitPricesOf`, 다음 제안의 예상 단가 · AI 제안의 가격 상승 검사): 결과 입력 전 단골 가게 주문 대기 줄 · 단가 없는 줄 · "주문 안 함"으로 끝난 줄은 뺀다 (실제로 산 값만).
5. 예) 우유(필요 96,000ml, 1팩 = 1,000ml) · 동네우유상회(배송 1일, 산 적 없음): 발주 신청 → 단골 가게 제안 96팩 · 금액 null → 승인 → 동네우유상회 주문 대기 → 사장님이 전화해 80팩 · 2,600원 · 배송비 3,000원 입력 → `REQUESTED` · 총액 211,000원 · 입고 예정 80,000ml. 다음 우유 제안의 예상 단가는 2,600원.

## 주문 · 결제 · 입고 결과

- 주문 접수 · 결제 · 금융 출금 · 비용 인식 · 정상 입고를 **각각 다른 상태로** 구분한다.
- 주문번호나 버튼 클릭만으로 결제 완료라고 판단하지 않는다. **결제 완료를 확인했을 때만** `PAID` 로 바꾸고 `paid_amount` · `paid_at` 을 채운다. 기존 데이터를 확인 없이 `PAID` 로 채우지 않는다.
- 온라인 쇼핑몰은 사장님이 주문서 링크로 쇼핑몰 화면에서 결제한다. 실행기 · AI 는 결제하지 않는다 ([온라인 쇼핑몰 주문 대기 · 주문서](#온라인-쇼핑몰-주문-대기--주문서)).
- 결과가 불명확하면 `CHECKING` 으로 두고 외부 주문 내역부터 조회한다. 재주문 · 다른 거래처로 대체 주문 · 중복 실행을 하지 않는다.
- 일부만 성공했으면 성공한 범위는 보존하고, 실패하거나 불명확한 범위만 처리한다.
- **정상 입고가 확인된 수량만** 재고에 반영한다.
- 대기가 끝나거나 연결이 끊겼다고 이미 보낸 주문이 취소된 것은 아니다.

## 직접 발주 · 입고 확정

UF-13 직접 주문 등록, UF-14 1 ~ 3단계와 끝내 안 온 수량의 정리다. 아래에서 **품목(줄)** 은 발주 안의 품목 한 개(`purchase_order_item`)다. API는 `POST /api/stores/{storeId}/purchase-orders`(직접 발주 등록) · `GET …/purchase-orders`(목록, `?status=`) · `GET …/purchase-orders/{id}`(상세) · `POST …/purchase-orders/{id}/receipts`(입고 확정) · `POST …/purchase-orders/{id}/lines/{lineId}/close`(안 온 수량 정리) · `POST …/purchase-orders/{id}/cancel`(발주 취소)다. 모두 `checkOwner` 를 먼저 한다.

1. 수량 단위: 발주 · 입고는 **구매 단위**(팩), 재고는 **관리 단위**(ml). 재고에 더할 양 = `normal_qty` × `units_per_order` (소수 셋째 자리 반올림). 환산은 발주 쪽이 하고 `recordReceipt` 는 관리 단위로 받는다.
2. `units_per_order` · `purchase_unit` 은 발주 등록 때 받은 값, 없으면 품목의 `pack_size` · `purchase_unit` 사본이다. 둘 다 없으면 400. 발주 당시 값을 남겨서 나중에 포장이 바뀌어도 그 발주의 환산은 그대로다.
3. 거래처: 요청에 `supplierId` 또는 `supplierName`. 둘 다 있으면 `supplierId`. 다른 매장 거래처면 400. 이름이면 그 매장에서 같은 이름을 찾고, 없으면 `REGISTERED` · `MANUAL` 로 만든다.
4. 직접 발주의 `workflow_key` 는 `MANUAL:{storeId}:{Idempotency-Key}` 다 (칸이 전역 UNIQUE 라 매장 번호를 넣는다, 64자 이하). 같은 키로 다시 보내면 새로 만들지 않고 처음 발주를 돌려준다. 같은 매장의 직접 발주 등록은 advisory lock 으로 한 번에 하나씩 처리한다 (같은 키 동시 요청 · 같은 이름 거래처 중복 생성 방지). 헤더가 없으면 서버가 키를 만들므로 중복을 막지 못한다.
5. 직접 발주 상태: 발주 `REQUESTED`, 줄 `ORDERED`, 결제 `UNKNOWN` (밖에서 주문 · 결제했지만 앱이 확인하지 않음, 확인 없이 `PAID` 금지). `approval_id` 는 NULL. 금액은 서버가 계산한다: 줄 금액 = 수량 × 단가(원 단위 아래 둘째 자리 반올림), `subtotal` = 줄 금액 합, `total_amount` = `subtotal` + 배송비. 주문 시각이 없으면 지금, 미래면 400.
6. 입고 확정 중복 방지: `Idempotency-Key` 헤더 → 줄마다 `receipt_item.idempotency_key = RECEIPT:{키}:{purchaseOrderItemId}`, 장부 키 `RECEIPT:{receiptItemId}`. 같은 키 · 같은 줄로 다시 보내면 처음 입고 확인으로 결과를 돌려준다 (`replayed = true`, 줄 상태 · 남은 수량은 지금 값). 같은 키를 다른 내용으로 쓰면 409: 이 발주에서 그 키로 확정한 줄 전체와 요청 줄이 정확히 같고, 줄마다 도착 · 정상 · 파손 · 오배송 수량도 같아야 재요청이다 (예: [A, B] 확정 뒤 [A], [A] 확정 뒤 [B], 정상 8 → 9 는 모두 409). 도착 시각 · 소비기한 · 메모는 비교하지 않는다. 화면은 수량을 고치면 새 키를 만들고, 같은 키는 응답을 받지 못해 똑같이 다시 보낼 때만 쓴다. 헤더가 없으면 서버가 키를 만든다.
7. 검증: `arrived = normal + damaged + wrong` (파손 · 오배송이 없으면 0), 도착 > 0, 나머지는 0 이상, `arrived ≤ 남은 수량(주문 − 이전 도착 합)`, 도착 시각은 미래 아님. 같은 줄을 두 번 넣거나 다른 발주의 줄이면 400. 한 번에 여러 줄이면 하나라도 틀리면 전부 400 이고 아무것도 저장하지 않는다.
8. 상태 갱신: 품목은 도착 합 = 주문 → `RECEIVED`, 일부 → `PARTIALLY_RECEIVED`. 발주는 입고 확정 · 안 온 수량 정리 뒤 같은 규칙으로 다시 정한다: 모든 품목이 끝났으면 전부 다 받았을 때 `RECEIVED`, 하나라도 정리(`CLOSED_REMAINING`) · 거절됐으면 `CLOSED`. 아직 받을 품목이 있고 받은 품목도 있으면 `PARTIALLY_RECEIVED`, 그 밖에는 그대로 (아무것도 안 받은 품목 하나만 정리하면 `REQUESTED` 유지). 파손 · 오배송도 "도착"으로 센다 (정정 · 보류 수량 후속 전환은 범위 밖). `RECEIVED` · `CLOSED` · `CANCELED` 발주와 `RECEIVED` · `REJECTED` · `CLOSED_REMAINING` 품목은 더 받지 않는다 (400).
9. 장부 발생 시각은 `arrived_at`, 없으면 `confirmed_at` 이다 (`arrived_at` 칸에도 같은 값을 넣는다).
10. 입고 확정은 발주 행을 `FOR UPDATE` 로 잠근 뒤 재요청 확인 · 남은 수량 검사를 한다. 동시에 두 번 확정해도 남은 수량을 넘지 않고, 같은 키의 재요청은 앞 요청의 결과를 본다.
11. 정상 수량이 0 인 줄은 입고 확인만 남기고 재고 반영을 건너뛴다. 사용 중지 · 초기 재고 없는 품목도 받는다 (장부는 남기고, 기준점 이전 기록은 계산에서 빠진다: [재고 계산](#재고-계산) 3).
12. 입고 장부 단가(`inventory_transaction.unit_cost`) = 발주 단가(`unit_price`) ÷ `units_per_order` (관리 단위 1당, 소수 넷째 자리 반올림). 예) 우유 1팩(1000ml) 2,500원 → 2.5. 같은 단가를 단가 이력(`item_cost`)에 입고 단가(`RECEIPT_PRICE`)로도 남겨 메뉴 원가가 실제로 산 값을 따라가게 한다 (`MenuCostService.recordReceiptCosts`, 정상 수량이 0 인 줄은 빼고 확정 한 번에 한 번, [#314](https://github.com/SongJunPyo/NanSoGong/issues/314)). 적용 시작은 도착 시각이 아니라 **입고 확정 시각**이다 (도착 시각을 과거로 넣어도 지난 시점 원가 · 이미 쓴 판매 차감 단가가 바뀌지 않게). 재요청은 새 입고 품목이 없으므로 기록도 늘지 않는다. 소비기한(`expiry_date`)은 저장만 한다 (입고분별 잔량 관리는 범위 밖).

13. **안 온 수량 정리** (#244): 다 오지 않은 품목을 "남은 수량은 안 받는다"로 끝낸다. 예) 우유 12팩 중 10팩 도착, 2팩은 품절 → 2팩 정리. 품목 `CLOSED_REMAINING` · `closed_at` · `close_reason`(이유 필수, 255자, 앞뒤 공백 제거). 이미 받은 수량 · 재고는 그대로이고 장부를 남기지 않는다. 정리한 수량은 입고 예정에서 빠져 [발주 필요량](#발주-필요량)에 다시 잡힌다.
    - 정리할 수 있는 품목: `ORDERED` · `ACCEPTED` · `PARTIALLY_RECEIVED`. 다 받은 품목(`RECEIVED`) · 거절된 품목은 409. 이미 정리한 품목이면 바꾸지 않고 그대로 200 (처음 이유 · 시각 유지).
    - 전송 전(`READY_TO_SEND`) 발주는 409 다. 정리한 품목도 그대로 전송되면 주문은 나가는데 입고는 막힌다. 고칠 게 있으면 발주를 취소한다 (14).
    - 아무것도 안 온 발주의 품목을 모두 정리해도 `CANCELED` 가 아니라 `CLOSED` 다 (주문은 했지만 안 옴). 그 뒤 취소는 409 다. 잘못 등록한 발주는 정리 대신 취소를 쓴다 (14).
    - 상세 · 입고 확정 응답의 정리한 품목은 `remainingQty`(더 받을 수량) 0 이다 (입고 확정 재요청도 지금 상태로 0). 상세는 `closedAt` · `closeReason` 도 준다. 안 온 수량은 주문 − `arrivedQty` 다.
14. **발주 취소** (#244): 잘못 등록한 직접 발주(`order_method = MANUAL`)나 전송 전(`READY_TO_SEND`) 발주를 `CANCELED` 로 끝낸다. 실제 거래처 · 쇼핑몰 주문을 취소하지 않는다 (자동 취소는 [현재 범위 밖](#현재-범위-밖)).
    - 이미 보낸 `API` · `BROWSER` 주문은 400 (거래처에서 취소한 뒤 안 온 수량을 정리한다). 승인 발주의 보내기가 진행 중(`RUNNING`)이면 409, 보내기 전이면 보내기도 멈춘다 ([발주 실행](#발주-실행) 7). 도착한 수량이 하나라도 있으면 409 (안 온 수량을 정리한다). 끝난 발주(`RECEIVED` · `CLOSED`, 품목을 모두 정리한 발주 포함)는 409, 이미 취소된 발주는 그대로 200.
    - 아직 받을 품목을 모두 정리한다. `close_reason` 은 `발주 취소` 또는 `발주 취소: {이유}` (이유는 선택, 240자). 발주 표에 취소 이유 칸이 없어서 품목 칸에 남긴다.
15. 결과 불명(`NEEDS_CHECK`) 발주는 안 온 수량 정리 · 취소 모두 409 다. 실제로 오고 있을 수 있어서, 정리하면 같은 부족분으로 또 주문이 나갈 수 있다. 주문 결과를 먼저 확인한다.
16. 안 온 수량 정리 · 취소는 입고 확정과 같은 발주 행 잠금(`FOR UPDATE`)을 잡는다. 동시에 들어와도 차례로 처리되어 받을 수량을 넘지 않는다 (입고가 먼저면 다 받은 품목이라 정리 409, 정리가 먼저면 입고 400).

## 쿠폰

- 쿠폰 조건은 AI가 제안하고, 서버가 예산 · 마진 · 제외 조건 · 재고 · 기존 쿠폰과의 충돌을 검증한다.
- 정해진 횟수 안에서 고쳐도 맞지 않으면 보류하고 사유를 안내한다. AI가 다른 목표(차순위 목적)로 바꿔 다시 만들지 않는다. 다른 목표는 사장님이 다시 추천 요청 · 운영 설정 목표 변경으로 검토한다 (#250).
- **운영 설정** (`GET` · `PUT /api/stores/{storeId}/coupons/settings`, #149): 목표 · 월 예산 · 제외 메뉴 · 제외 시간대 · 재조정 한도를 매장마다 하나 저장하고 다음 추천부터 다시 쓴다. 저장은 통째로 바꾼다.
  - 목표 `goal` (#258): 쿠폰 조건 칸 기준이다. **목표 = AI 가 주로 고르는 칸이고, 다른 칸을 막지 않는다** (예: `SLOW_HOURS` 인데 메뉴 지정 가능). 근거 자료와 함께 [계약](../../contracts/coupon-suggest/README.md#목표-goal-258)에 있다
    - `SLOW_HOURS`(한가한 시간대 매출 → `timeRanges`, 근거 시간대별 판매) · `SLOW_DAYS`(한가한 요일 매출 → `daysOfWeek`, 근거 요일별 판매) · `SLOW_MENUS`(덜 팔리는 메뉴 판매 → `menuIds`, 근거 메뉴별 판매 수량)
    - 재방문 · 신규 고객은 손님을 고르는 조건 칸 · 손님 단위 자료가 없어 뺐다. 생기면 다시 추가한다
  - 월 예산 `monthlyBudget`: 0 이상 원 단위 정수. 제외 메뉴 `excludedMenuIds`: 이 매장 **기본 메뉴**만 (옵션 · 다른 매장 · 없는 메뉴는 400 `COUPON_EXCLUDED_MENU_INVALID`), 중복은 하나로 50개까지
  - 제외 시간대 `excludedHours`: `[{start, end}]` 한국 시간 `HH:mm`, 시작 < 끝 (자정을 넘으면 두 구간), 5개까지. 재조정 한도 `readjustLimit`: 1 ~ 2
  - 저장한 적이 없으면 `configured: false` 와 기본값(재조정 한도 2)을 준다. 예전 값이 규칙과 다르면(목표가 한글 문장인 데모 값 등) 그 칸만 비워서 준다
- **제안 시작** (`POST /api/stores/{storeId}/coupons/suggestion-jobs`, #151): `AgentJobStartService.start` 로 `COUPON_SUGGEST` 작업을 시작한다. 새로 시작하면 202, 새 추천 작업이 진행 중이면 그 작업을 200. 작업 입력은 빈 객체다 (재생성은 아래). 설정 · 원가 · 판매가 부족해도 시작하고, 사전 점검 보류(`NEEDS_FIX`)로 사유를 보여 준다.
  - 업무 키 = `coupon:store:{storeId}:{AI 가 새로 만든(AI_GENERATED) 가장 최근 쿠폰 제안 번호(상태 무관), 없으면 0}`. 새 추천 작업만 `AI_GENERATED` 를 저장하므로, 작업이 도는 동안은 재생성 · 직접 수정 버전이 저장돼도 키가 그대로다 → 두 번 눌러도 · 진행 중 작업 조회도 그 작업 하나다. 제안이 저장되면 다음 새 추천은 새 키라 **기존 추천을 대체하지 않고 따로 쌓인다** (결정 전 추천이 여럿일 수 있다). 같은 업무의 새 버전(옛 버전은 대체됨)은 재생성 · 직접 수정만 만든다
  - 단, 가장 최근 새 추천이 아직 사전 점검 보류(`NEEDS_FIX` · `PRECHECK`, 조건 없음)면 그 업무 키를 그대로 쓴다. 설정 · 원가를 채우기 전에 여러 번 눌러도 빈 보류 추천이 쌓이지 않고 다음 결과가 대체한다
  - 새 키의 업무에는 아직 제안이 없다 (업무의 첫 버전은 새 추천이 만들고, 그 번호는 늘 키의 번호보다 크다). 그래서 승인 쿠폰의 `coupon.workflow_key`(전역 UNIQUE)와 겹치지 않는다
  - 결과 제안: 검증 통과는 `PENDING`(승인 가능), 사전 점검 · 검증 실패는 `NEEDS_FIX`(승인 불가, `evidence.stage` · `evidence.issues` 가 사유 · 보완 항목)
- **진행 중 작업 조회** (`GET /api/stores/{storeId}/coupons/suggestion-jobs/running-job`, #573): 진행 중인 `COUPON_SUGGEST` 작업을 `{ runningJob }` 으로 준다. 없으면 `null`. `suggestionId` 가 없으면 새 추천 작업(시작과 같은 업무 키), 있으면 그 추천의 업무 키로 도는 작업(재생성)이다. 화면은 다시 들어왔을 때 이 작업을 이어서 조회하고, 추천 상세는 도는 동안 직접 수정 버튼을 끈다. 남의 매장은 403, 없거나 다른 매장 · 쿠폰이 아닌 `suggestionId` 는 404
- **추천안 직접 수정** (`POST /api/stores/{storeId}/coupons/suggestions/{suggestionId}/edits`, #194): 고친 조건 전체(`condition`, 검증 요청 모양)와 수정 이유(`changeReason`, 선택)를 받아 조건 검증과 같은 계산으로 다시 검증한다. AI 를 부르지 않는다.
  - 통과하면 새 버전(`OWNER_EDITED` · `PENDING`, 부모 = 고친 버전, `change_reason`)을 201 로 주고 같은 업무의 결정 전 버전은 대체됨. `evidence` 는 AI 저장과 같은 모양(`stage: null` · 마지막 검증)
  - 실패하면 **저장하지 않고** 422 `{ code: COUPON_CONDITION_INVALID, message, validation }` (버전이 쌓이지 않게). 형식 오류는 400
  - 고칠 수 있는 것은 그 업무의 **최신 버전**이고 검토 대기 · 보완 필요(`VALIDATION`) · 사장님 보류(`ON_HOLD`, 결정이 아니다)인 쿠폰 추천안. 사전 점검 보류(`PRECHECK`, 조건 없음) · 승인 · 반려 · 대체 · 옛 버전, 같은 업무 키에 승인 버전이 있으면 409
  - 같은 업무 키로 AI 작업(재추천)이 도는 중이면 409 ("AI 가 다시 추천하는 중이에요"). 뒤에 저장되는 AI 결과가 고친 버전을 대체하기 때문이다. 화면은 진행 중인 작업이 있으면 수정 버튼을 끈다
  - 최신 여부 · 상태 · 승인 여부 · 진행 중 작업은 업무 키를 잠근 뒤 다시 확인한다 (진행 중 작업은 작업 행을 잠그지 않고 본다 — AI 저장은 작업 행 → 업무 키 순서로 잠근다)
- **추천안 재생성 요청** (`POST /api/stores/{storeId}/coupons/suggestions/{suggestionId}/regenerations`, #195): 바꾸고 싶은 점(`request`, 1 ~ 300자)으로 AI 가 새 버전을 만든다. 요청 자연어는 LLM 이 해석하고, 계산 · 검증은 처음 추천과 같다.
  - 기준 제안과 **같은 업무 키**로 `COUPON_SUGGEST` 작업을 시작한다 (202). 작업 입력 · `request_params` = `{ baseSuggestionId, request }`
  - 같은 업무 키로 AI 작업(다른 재생성)이 진행 중이면 409 `COUPON_SUGGESTION_JOB_RUNNING` ("AI 가 다시 추천하는 중이에요"). 그 작업을 돌려주면 새 요청 문구가 어디에도 남지 않기 때문이다 (직접 수정과 같음)
  - 요청할 수 있는 것은 그 업무의 **최신 버전**이고 검토 대기 · 보완 필요(두 단계 모두) · 사장님 보류(결정이 아니다, 직접 수정과 같음)인 쿠폰 추천안. 승인 · 반려 · 대체 · 옛 버전은 409. 다른 업무의 추천이 결정됐어도 결정 전 추천은 요청할 수 있다. 없는 제안 · 다른 매장 제안은 404, 형식 오류는 400
  - 맥락(`coupon-context`)의 `baseSuggestion` = 기준 제안 `{ suggestionId, version, status, payload, evidence }`. 재생성이 아니면 `null`
  - 저장(`saveFromJob`)할 때 **Spring 이 작업 행(`request_params`)으로** 부모 = 기준 제안, `change_source = REGENERATE_REQUESTED`, `change_reason` = 요청 문구를 채운다 (Python 저장 요청에는 넣지 않는다). 기준 제안이 같은 매장 · 업무 키 · 유형이 아니면 400. 결정 전 버전은 대체됨
- **추천안 결정** (`POST /api/stores/{storeId}/coupons/suggestions/{suggestionId}/decisions`, #226): `decision`(`APPROVED` · `ON_HOLD` · `REJECTED`) · `reason`(선택, 500자). 새로 결정하면 201, 같은 결정을 다시 보내면(동시 포함) 처음 결과를 200.
  - 결정할 수 있는 것은 그 업무의 **최신 버전**이고 검토 대기 · 보류(결정이 아니라 다시 결정할 수 있다)인 쿠폰 추천안. 보완 필요 · 반려 · 대체 · 옛 버전, 같은 업무 키에 승인 버전이 있으면(승인일 때), 같은 업무 키로 AI 작업이 진행 중이면 409. 업무 키를 잠근 뒤 확인한다
  - 승인은 **현재 조건으로 다시 검증**한다 (조건 검증과 같은 계산). 실패하면 아무것도 저장하지 않고 422 `{ code: COUPON_CONDITION_INVALID, message, validation }`
  - 승인 → 한 트랜잭션에서 `approval`(`approved_scope` = 그 버전 `payload`) · 제안 `APPROVED` · `coupon`(`PENDING` = POS 반영 대기, `conditions` = `payload` + `maxDiscountAmount`, `workflow_key` = 제안의 업무 키) · `execution`(`COUPON_CREATE` · `PENDING`, 키 `COUPON_CREATE:{업무 키}`). 보류 · 반려는 `approval` 과 제안 상태만
  - POS 연동(연결된 `TOSS_PLACE`, 여럿이면 번호가 가장 작은 것)이 없으면 승인은 409 `COUPON_POS_NOT_CONNECTED` (`coupon.integration_id` 필수). 보류 · 반려는 된다
  - 승인만으로 "발행 완료"가 아니다. POS 반영은 아래 "POS 반영"
- **POS 반영** (#227 · #393, UF-07 6 ~ 8 · UF-20): 토스 POS 에는 쿠폰 등록 API 가 없어서, **우리 토스 POS 플러그인(`pos-plugin/`)이 쿠폰을 받아 가는 것**을 POS 반영으로 본다. 손님에게 줄 쿠폰 번호는 만들지 않는다 (UF-07 "역동기화는 고객 채널 배포가 아니다").
  - 승인이 만든 실행(`COUPON_CREATE` · `PENDING`)을 **1분마다 도는 작업**(`CouponPosSyncJob` · ShedLock `lockAtMostFor` 12분, `app.coupon.pos-sync-job-enabled`)이 보내기 직전 확인을 한다. 승인 요청 안에서 바로 하지 않는다 (실패 · 재시도 경로를 하나로)
  - 보내기 직전 확인 (UF-19): ① 운영 기간이 지나지 않았는지 ② **승인 때와 같은 현재 조건 재검증**(`CouponSuggestService.revalidateApproved` — 대상 메뉴 판매 중지 · 삭제, 원가 · 마진, 제외 메뉴 · 시간대, 예산, 다른 쿠폰과 충돌. 이 쿠폰 자신은 진행 쿠폰 · 예산에서 빼고, 시작일이 지난 것 · 재고 충돌은 보지 않는다), 결과는 `execution.scope_check` ③ 쿠폰의 POS 연동이 `CONNECTED` 인지. 아니면 `FAILED` + 사유. ①② 는 다시 해도 같아 재시도 불가(`retryable: false`), ③ 은 연동을 다시 이으면 재시도 가능
  - 통과하면 실행 `CHECKING`(플러그인 대기, 사유 "POS 에서 난소공 플러그인이 쿠폰을 받아 가면 반영돼요"), 쿠폰은 `PENDING`(반영 대기) 그대로. POS 가 꺼져 있으면 켤 때까지 기다린다 (확인 횟수 · 직접 확인 안내 없음)
  - 플러그인이 쿠폰 목록(`POST /api/pos-plugin/coupons/applicable`)을 부르면 **그 연동의** 플러그인 대기 쿠폰을 보내기 직전 확인(①②③)을 한 번 더 한 뒤(POS 가 꺼져 있던 사이 원가 · 조건이 바뀌었을 수 있다) `SYNCED` · `pos_coupon_code` = `NSG-{couponId}` · `pos_synced_at`, 실행 `SUCCEEDED` · `external_ref` 같은 코드. 막히면 보내기 직전 확인과 같은 `FAILED`. 다른 연동(예: 해제 뒤 다시 연결한 다른 연동)의 쿠폰은 그 POS 에 안 나오므로 바꾸지 않는다. 실행을 잠근 뒤 아직 `CHECKING` 일 때만 바꾼다. 예전 POS 등록 방식에서 `CHECKING` 으로 남은 쿠폰도 같이 정리된다
  - 확인 중 서버가 멈춰 `RUNNING` 인 채로 15분이 지난 실행은 **실행 · 쿠폰을 한 트랜잭션에서** 재시도 가능한 `FAILED` 로 정리한다 (외부에 보낸 것이 없어 다시 확인하면 된다. 중간에 `CHECKING` = 플러그인 대기로 남지 않게). 작업 잠금(12분)보다 길게 잡아 다른 서버가 아직 확인 중인 실행을 집지 않는다
  - 플러그인을 기다리는(`CHECKING`) 사이 운영 기간이 끝난 쿠폰은 회차마다 재시도 불가 `FAILED`("POS 플러그인이 받아 가기 전에 운영 기간이 지났어요")로 정리한다. 결과 화면은 반영 대기 동안 5초마다 읽되 약 10분(120번) 뒤 멈춘다
  - 재시도 (`POST …/coupons/{couponId}/sync-retries`, 202): 다시 해 볼 만한 `FAILED` 만 같은 실행으로 다음 회차에 다시 확인한다. 아니면 409: `COUPON_POS_CHECKING`(플러그인 대기) · `COUPON_POS_ALREADY_SYNCED` · `COUPON_POS_ALREADY_PENDING` · `COUPON_POS_UNSUPPORTED`(예전 방식의 미지원) · `COUPON_POS_NOT_RETRYABLE`(기간 만료 · 조건 변경 → 새로 추천)
  - 결과 조회 (`GET …/coupons/{couponId}/pos-sync`): 쿠폰 POS 상태 · POS 쿠폰 코드 · 반영 시각 · 실행 상태 · 사유 · 재시도 가능(`retryable`)
- **POS 플러그인 적용 · 사용 기록** (#393): 플러그인 API `/api/pos-plugin/coupons/**` 의 모양 · 계산은 [계약](../../contracts/pos-plugin/README.md)에 있다.
  - 인증은 로그인 대신 **연동마다 발급한 키** 헤더 `X-Plugin-Key`(별도 보안 체인 · `PosPluginKeyFilter`). 사장님이 앱(설정 > 연동 관리 > 토스 POS)에서 `POST /api/stores/{storeId}/integrations/{integrationId}/plugin-key` 로 발급하고(응답에만 한 번, DB 에는 SHA-256 `integration.plugin_key_hash`), POS 플러그인 설정 탭에 넣는다. 다시 발급하거나 연결을 해제하면 전 키는 못 쓴다. 매장은 그 키의 연동으로 정하고, 본문 `merchantId` 가 그 연동의 가맹점 ID 와 다르면 403 `PLUGIN_KEY_MISMATCH`
  - 적용은 **장바구니 + 주문 할인으로 새 주문(`order.add`)을 만들고 장바구니를 비우는** 방식이다. 직원은 주문 목록에서 결제한다. 장바구니 줄 할인 · 결제 중 할인 덧붙이기는 결제 오류 · POS 화면 미반영으로 쓰지 않는다 (2026-12-03 테스트 가맹점 시험, #354)
  - 쿠폰 1번 = 메뉴 1개 할인. 쓸 수 있는 쿠폰 · 할인액 · 사용 한도(사용 수 + 잡힌 적용 예약 < min(발행 수량, 사용 한도), 사용 수에서는 되돌린 것이 확실한 사용만 뺀다)는 계약을 따른다. 대상 메뉴는 장바구니 상품 이름의 POS 메뉴 연결로 찾는다 (판매 수집과 같은 코드). 직원이 금액 · % 를 넣지 않는다. 장바구니에 다른 할인이 있으면 플러그인이 적용하지 않는다
  - 적용(`/apply`)은 쿠폰 행을 잠그고 한도 1회분을 5분 동안 예약한다(`coupon_apply_hold`). `/use` 는 예약의 할인액으로 기록하고(플러그인이 보낸 금액을 믿지 않는다), 주문을 못 만들면 `/release` 로 푼다
  - 사용 기록은 `coupon_redemption` `USE`(`external_event_id` = `plugin-order:{토스 주문 ID}`, 같은 주문은 한 번). `sales_order_id` 는 판매 수집(#352)이 토스 주문을 저장할 때 잇는다. 결제 취소 · 환불(`CANCEL` · `REFUND`)은 웹훅 #353 · #352 와 같이 한다
- **제안 맥락 · 조건 검증** (Python 쿠폰 제안 그래프용 내부 API, #150): `GET /internal/ai-jobs/{jobId}/coupon-context` · `POST …/coupon-conditions/validate`. 쿠폰 제안(`COUPON_SUGGEST`) · 진행 중 · 요청자가 있는 작업만 (아니면 409). 칸 · 계산식 · 코드는 [계약](../../contracts/coupon-suggest/README.md)에 있다.
  - 맥락 메뉴는 판매 중인 기본 메뉴(삭제 · 판매 중지 제외, 제외 메뉴 포함). 원가는 메뉴 원가 일괄 계산(`MenuCostService.getCosts`)이 `COMPLETE` 일 때만, 최근 판매는 어제까지 28일을 지금 기본 메뉴 연결로 센다 (하루도 받지 못했으면 null)
  - 사전 점검: 설정 없음 · 목표나 월 예산 없음(`NO_COUPON_SETTINGS`), 제외 메뉴 밖에 원가가 확인된 메뉴가 없음(`COST_UNKNOWN`) · 원가는 있지만 할인 상한이 0 보다 큰 메뉴가 없음(`NO_DISCOUNTABLE_MENU`), 판매를 받지 못함(`NO_SALES_DATA`). 예산은 사전 점검이 아니라 검증의 `OVER_BUDGET` 이 본다
  - 진행 쿠폰 · 예산 사용액은 승인된 `coupon` 행 중 POS 반영 대기 · 완료 · 확인 중인 것만 센다. 예산 사용액 = 운영 시작일이 그 달인 쿠폰의 최대 할인 부담 합계 (쿠폰은 시작한 달에 전액). 부담을 계산할 수 없는 쿠폰(수량 제한 없음 · 할인 모름)이 있으면 그 달 예산은 계산 불가(`BUDGET_UNKNOWN`)
  - 기간 충돌은 메뉴 · 날짜 · 요일 · 시간대가 모두 겹칠 때만. 적용 메뉴가 글로만 적힌 예전 쿠폰은 대상 불명으로 보고 충돌 판단에서 뺀다
  - 마진 기준은 메뉴별 1개당 최대 할인 = (판매가 − 원가) × 50% (`LOW_MARGIN`)
  - 재고 충돌(`STOCK_CONFLICT`)은 대상 메뉴의 지금 레시피 재료 중 재고 상태가 부족(`SHORTAGE`: 0 이거나 발주 검토 기준 이하) · 확인 필요(`CHECK_NEEDED`: 추정 재고 음수)인 재료가 있을 때 메뉴마다 낸다. 상태는 재고 현황 목록과 같은 값이다. 부족은 추정 재고 + 입고 예정(재고 현황의 `incomingQty`)으로 다시 판정해도 부족일 때만 충돌이다 (발주 검토 기준 이하는 발주 주기마다 생겨, 이미 발주한 재료로 승인을 막지 않는다). 확인 필요는 기록이 맞지 않아 입고 예정과 상관없이 충돌이다. 재고를 모르는(`NOT_INITIALIZED`) · 발주 검토 기준이 없는(`NO_THRESHOLD`) 재료, 사용 중지 재료, 레시피가 없는 메뉴는 판단하지 않는다. 할인으로 늘어날 판매량은 보지 않는다. 추천 검증 · 직접 수정 · 승인에서 보고, POS 보내기 직전 재검증에서는 보지 않고 재고도 읽지 않는다 (재고는 판매 · 입고로 수시로 바뀌어, 승인한 쿠폰을 재시도 불가 실패로 만들지 않는다). 재고 현황은 부르는 쪽 트랜잭션과 따로 연 읽기 전용 `REPEATABLE_READ` 트랜잭션에서 읽는다. 추정 재고와 입고 예정을 같은 시점으로 봐서 그 사이 확정된 입고를 두 번 세지 않으려는 것이다 (승인 트랜잭션은 READ COMMITTED 그대로 둔다)
  - 형식 오류(메뉴 · 요일 중복, 할인율 1 ~ 99 밖, 원 미만 할인액, 기간 · 시간 역순)는 400, 내용 문제는 200 + `issues`. 저장하지 않는다
- **승인 쿠폰 수정·취소**: 사장님의 최종 확인으로 실행한다. 수정은 AI 추천과 같은 예산·마진·제외·재고·기간 충돌 검증을 통과해야 한다. 원 쿠폰 조건·사용 장부는 수정하지 않고 새 승인과 새 쿠폰 버전을 만든다. 원 쿠폰은 REPLACED, 새 버전은 ACTIVE·POS 반영 대기다. 종료·취소·대체된 버전은 수정하지 않는다. 기존 쿠폰과의 충돌만 제외하며 사용 부담을 임의로 해제하지 않기 위해 이전에 승인한 예산은 계속 보수적으로 확보한다.
- 취소는 STOPPED로 기록하며 새 POS 적용을 차단한다. 이미 적용 중인 결제의 사용 기록·기존 승인·조건은 남긴다. 취소한 이전 버전을 새 버전으로 되돌리거나 자동 재발행하지 않는다. 반복 요청은 한 번만 반영한다. API는 [쿠폰 수정·취소](backend.md#쿠폰-수정--취소)를 따른다.
- 사용자 승인 · POS 반영 · 실제 사용은 각각 다른 상태로 관리한다.
- 쿠폰 발행 방식은 POS 역동기화다: 승인한 쿠폰을 토스 POS 의 난소공 플러그인이 받아 가 POS 에서 적용한다 (#393).
- 승인 후 POS 반영은 **Spring(쿠폰 · 연동)이 실행**한다: `execution`(`COUPON_CREATE`) · 보내기 직전 확인 · 플러그인 대기(`CHECKING`). Python AI는 쿠폰 제안까지만 만든다 (정해진 API 호출이라 AI 판단 · 인증 대기가 없다).

- **사용 현황·성과 조회**: 공개 API와 응답은 [쿠폰 성과 조회](backend.md#쿠폰-사용-현황--성과-조회)를 따른다. coupon 행 · coupon_redemption만 직접 읽고, 매장 전체 전후 매출은 기존 매출 service를 사용한다. 조회가 승인 · POS 등록 · 운영 종료나 판매를 변경하지 않는다.
  - 목록은 운영 기간이 조회 기간과 겹치는 쿠폰이며, 운영 예정/중/종료는 한국 오늘과 유효 기간으로 정한다. POS 반영 상태와 구분하고 승인 시각을 생성 시각으로 대신하지 않는다.
  - 수신 장부의 USE 발생일(한국 날짜)을 실적 기간으로 잡고 그 원본을 되돌리는 취소/환불을 조회 기준 시각까지 함께 반영한다. 늦게 도착한 취소도 원 사용일 실적을 바꾼다. 내역 조회는 이벤트 발생일을 기준으로 하므로 집계 기록 수와 다를 수 있다.
  - 같은 연동·외부 이벤트 재전송은 기존 DB 유일 키로 막는다. 같은 쿠폰·주문에 외부 이벤트가 다른 USE가 여러 개면 금액이 같아도 합치거나 복수 사용으로 확정하지 않는다. 수집 계약 [#239](https://github.com/SongJunPyo/NanSoGong/issues/239) 확정 전까지 INCONSISTENT로 두고 사용 건수·할인액·적용 매출을 null로 반환한다. 원본 이벤트 수와 내역은 보존한다. 금액이 다른 중복, 원본/주문 연결 누락, 다른 쿠폰·연동·POS 코드의 기록도 모순 사유를 표시한다. 단 POS 플러그인 사용 기록(`external_event_id` = `plugin-order:…`, #393)은 토스 주문마다 한 번만 남아 판매 주문 연결(`sales_order_id`) 전에도 주문이 정해진 사용으로 센다 (주문 연결 누락이 아니다).
  - 완전한 원 할인액을 되돌리는 CANCEL은 그 주문 사용·할인·적용 매출을 0으로 만든다. 같은 취소의 재전송은 두 번 빼지 않는다. 취소/환불이 겹치거나 취소 금액이 원본과 다르면 의미를 임의로 정하지 않는다. REFUND의 저장된 음수 할인액은 순액에 반영하되, 남은 사용 여부와 order_amount의 증분/잔액 의미가 확정되기 전에는 사용 건수·적용 매출을 null로 둔다.
  - 수집 완료 범위·실제/데모 출처가 아직 확인되지 않은 장부이므로 모든 수치는 수신 기록 한정이다. 마지막 수신 시각이나 일반 판매 동기화 시각으로 전체 수집 완료를 판단하지 않는다. 기록 없음은 null이며, 확보된 정상 기록의 취소 후 실제 0과 구분한다. 발행량·사용률·전환율은 확인 전까지 null이고 발행 계획 수량·사용 한도를 실제 발행량 분모로 대신하지 않는다.
  - **사용 수집 상태 계약 (#239)**: `IntegrationCouponCollectionService.status`는 `useSupported=true`, `cancelSupported=false`, `refundSupported=false`를 반환한다. 플러그인 `/use`의 `plugin-order:{토스 주문 ID}`만 `PLUGIN_REPORTED`로 식별한다. 데모 연동은 `DEMO`, 그 밖의 기존 장부 이벤트는 `UNVERIFIED`, 혼합은 `MIXED`, 이벤트 없음은 `NONE`이다. `status`는 `NOT_RECEIVED` 또는 `PARTIAL`이며, 수신 0건을 실제 사용 0건으로 해석하지 않는다. `lastReceivedAt`은 조회 기간에 발생해 기준 시각까지 받은 이벤트의 최대 수신 시각이다. 모든 결과의 `complete`·`realPosVerified`는 false이고 `receivedFrom`·`syncedUntil`은 null이다. 판매의 `lastSyncedAt`·완료일은 이 값에 반영하지 않는다. 쿠폰 사용 현황·성과 API는 이 결과를 쿠폰의 POS 연동별로 함께 반환한다 ([쿠폰 사용 현황 · 성과 조회](backend.md#쿠폰-사용-현황--성과-조회)).
  - **취소·환불 수집 기준 (#239)**: 토스 주문의 `CANCELLED`나 주문 취소 웹훅만으로 쿠폰 할인 취소·결제 환불을 확정하지 않는다. `CANCEL`·`REFUND`를 쓰는 수집기는 원 `USE`의 매장·연동·쿠폰·주문을 확인하고 `original_coupon_redemption_id`로 연결한다. `external_event_id`는 원천의 안정적인 사건 식별자여야 하며 같은 `(integration_id, external_event_id)` 재전송은 기존 행과 같은 내용일 때만 무시한다. 플러그인 `/use`는 같은 주문 ID의 할인액·주문액·쿠폰이 기존 기록과 다르면 `409 COUPON_EVENT_CONFLICT`로 거절한다. 기존 기록은 그대로 두고, 아직 주문에 쓰지 않은 그 예약은 푼다. 서로 다른 사건 ID를 금액이 같다는 이유로 합치지 않는다. 할인액은 USE 양수, 되돌림 음수다. 전체 취소는 원 할인액 전부가 되돌아왔다는 근거가 있을 때만 사용 건수와 적용 매출을 0으로 만든다. 부분 환불의 `order_amount` 의미와 남은 사용 여부, 수정·누적·증분 사건의 구별은 원천 계약과 실기기 검증 전까지 미정이다. 현재는 부분 환불 사용 건수·적용 매출을 null로 둔다. 늦게 온 원본/되돌림은 원본 연결이 확인될 때까지 미확인으로 보존하고 완료 범위로 계산하지 않는다.
  - 매출 비교의 '중'은 조회 기간과 쿠폰 유효 기간이 겹치는 날 중 한국 어제까지다. 오늘·미래는 제외하되 사용 실적 조회 기간 자체는 바꾸지 않는다. 제외 후 운영일이 없으면 비교 불가다. '전'은 같은 달력 일수의 **쿠폰 시작 직전 기간**이다. 조회 시작이 쿠폰 시작보다 늦어도 비교 기준에 운영일이 들어가지 않도록 이 기준을 유지하고, 기간 사이 간격을 응답에 표시한다. 예) 12/1~31 쿠폰을 12/20~31로 조회하고 한국 오늘이 다음 해 1/1이면 '중'은 12/20~31, '전'은 11/19~30이다.
  - 전·중 매출에 하루라도 미수신이 있으면 증감은 null이다. 수신된 날만 골라 비교 기간을 줄이지 않는다. 매장 전체 영업일 매출·주문을 관측 비교한 것이며 대상 메뉴·요일·시간대만의 비교나 쿠폰으로 인한 순수 매출 증가로 해석하지 않는다.

## 메뉴 · 레시피

- 메뉴 후보의 네이버 검색 추이는 [백엔드 검색 관심도 계약](backend.md#메뉴-검색-관심도-조회)으로 조회한다. 상대 관심도는 POS 판매·재고·원가를 보완하는 자료이며 실제 검색 횟수나 매장 방문 수로 해석하지 않는다. 후보 키워드는 요청에서 지정한다. 이 조회만으로 AI 제안을 생성하거나 메뉴를 저장하지 않는다.
- AI 레시피는 초안이다. 사용자가 확인하고 추가/저장을 고르면 서버가 품목 · 단위 · 원가를 다시 검증한 뒤 운영 레시피로 반영한다. 별도의 승인 대기는 만들지 않는다.
- 옵션 메뉴의 AI 초안(#220)은 옵션 레시피처럼 기본 레시피 대비 증감량이다 (빼는 줄은 기본 레시피 품목만, 새 재료는 더하는 줄에만). 주고받는 모양은 [계약 예시](../../contracts/recipe-draft/README.md#옵션-메뉴-초안-220)에 있다.
- AI 초안 진행 중 작업 조회(`GET /api/stores/{storeId}/menus/{menuId}/recipe-drafts/running-job`, #574): 시작과 같은 업무 키(`recipe-draft:menu:{menuId}`)로 진행 중인 작업을 `{ runningJob }` 으로 준다 (없으면 `null`). 메뉴는 확인하지 않아 없는 · 다른 매장 메뉴도 `null` 이다. 화면은 다시 들어왔을 때 이 작업을 이어서 조회한다. 남의 매장은 403
- 신규 재료 단가처럼 확인되지 않은 수치를 만들어 넣지 않는다.
- 레시피를 저장할 때마다 `recipe_version` 행에 메뉴/옵션 · 저장 시각 · 제안 번호를 남기고, 새 레시피 줄을 그 버전에 연결한다 (#414). 빈 옵션 목록 저장도 버전이 남는다. 저장 당시 줄의 변경 여부나 보정 값은 계산하지 않는다. 구현-6-9는 버전 상세와 제안을 비교한다.
- AI 초안을 보고 저장하면 저장 요청에 제안 번호(`suggestionId`)를 같이 보내고, 저장 버전과 새 레시피 행에 남긴다 (#83, #78 · #315 결정). 직접 만든 레시피는 비운다.
  - 줄마다 출처(`source`)는 지금은 항상 `OWNER` 다. 사장님이 초안을 얼마나 고쳤는지는 구현-6-9 에서 제안과 저장된 레시피를 비교해 계산한다.
  - 없거나 다른 매장 제안 · `MENU` 제안이 아님 · 옵션 메뉴 · 다른 메뉴의 초안이면 400 이고 아무것도 저장하지 않는다. 다른 메뉴인지는 업무 키(`recipe-draft:menu:{menuId}`)로 본다.
  - 제안의 상태 · 최신 버전인지는 보지 않는다. 화면이 보여 준 버전 그대로 연결한다.
  - 연결한 제안이 결정 전(`PENDING` · `ON_HOLD` · `NEEDS_FIX`)이면 확인 완료(`ACKNOWLEDGED`)로 바꾼다. 승인 대기가 없는 제안이라 쓰고 나면 홈 · 제안 전체보기 · 알림의 검토 대기에서 빠진다. 대체 · 만료된 옛 버전은 상태를 바꾸지 않는다. 승인 기록(`approval`)은 남기지 않는다.
  - 다시 저장하면 새 행에는 그때 보낸 제안이 붙고, 닫힌 행은 그때 본 제안을 그대로 가진다.
- 앱에 메뉴를 등록했다고 POS 판매를 시작하거나 자동 발주로 이어가지 않는다.
- 카테고리 · 시즌 · 사이즈 · 온도 (UF-15)
  - `menu.category` 는 이름(문자열)이다. 카테고리 등록(`POST …/menus/categories`)은 그 이름의 상위 분류(`DRINK` · `FOOD`)와 시즌 여부를 `menu_category` 에 둔다. 같은 매장에서 대소문자만 다른 이름은 409, '전체' 는 400 이다.
  - 카테고리 목록(`GET …/menus/categories`)은 등록한 카테고리 뒤에, 등록하지 않았지만 기본 메뉴가 쓰는 이름(POS 에서 들어온 메뉴 등)을 `id` · `group` 이 `null` 인 행으로 붙인다.
  - 등록한 시즌 카테고리의 메뉴는 판매 시작 · 종료 월(1~12)이 모두 있어야 한다. 그 밖의 카테고리 메뉴에 판매 기간을 보내면 400 이다. 시작 월이 종료 월보다 크면 해를 넘긴다 (12월~4월).
  - 사이즈(`SMALL` · `REGULAR` · `LARGE`) · 온도(`HOT` · `ICE`)는 메뉴 정보다. 레시피 · POS 연결과 묶지 않는다. 메뉴 수정은 통째로 바꾸므로 비운 칸은 지운다.
- 삭제 · 복구 · 가격 변경 기록 (UF-15)
  - 기본 메뉴 삭제(`DELETE …/menus/{menuId}`, 204)는 행을 지우지 않고 `deleted_at` 만 남긴다. 판매 상태 · 레시피 · POS 연결 · 지난 판매는 그대로다. 다시 지워도 처음 삭제 시각을 둔다. 복구(`POST …/restore`)는 `deleted_at` 을 비운다.
  - 옵션은 삭제 · 복구 주소로 바꾸지 않는다 (400). 판매 상태를 `INACTIVE` 로 바꾼다.
  - 삭제된 메뉴는 목록에 `deletedAt` 과 함께 나온다 (메뉴 기록 · 복구용). 메뉴 · 옵션 수정, 판매 상태 변경, 옵션 추가, 레시피 저장, AI 레시피 초안은 409 다. 레시피 초안 맥락과 POS 연결 후보에서 빠지고, POS 메뉴 연결도 새로 할 수 없다 (400).
  - 기본 메뉴의 판매가가 바뀌면 `menu_price_history` 에 바꾸기 전 · 후 가격을 남긴다. 응답의 `priceHistory` 는 최근 것부터다.
- 메뉴 · 레시피 API 의 오류는 `{ code, message }` 다 (`MenuExceptionHandler`). `message` 가 화면에 그대로 보여 주는 문구다.
- 레시피는 저장할 때마다 통째로 바꾼다. 기존 행은 지우지 않고 닫아서(`valid_to`) 지난 판매가 그때 레시피로 계산되게 한다.
- 레시피는 저장 시각부터 적용한다(`valid_from`). 단, 메뉴(또는 옵션)의 **첫 레시피**(닫힌 행도 없을 때)는 1970-01-01(`Instant.EPOCH`)부터 적용해서 저장 전에 팔린 판매에도 쓴다. 신메뉴가 POS 에서 먼저 팔리고 레시피를 나중에 넣어도 `NEEDS_FIX` 재시도에서 차감되고, 지난 날짜 원가도 계산된다. 지웠다가 다시 넣은 옵션 레시피는 첫 레시피가 아니다. 이미 `DONE` 인 판매는 다시 차감하지 않는다.
- 판매 차감이 빈 결과 · 음수 사용량을 받지 않게 저장할 때 막는다 (판매 차감의 판정은 [판매 → 재고 차감](#판매--재고-차감)).
  - 기본 메뉴 레시피는 재료가 한 줄 이상이어야 한다. 빈 목록이면 400. 재고를 쓰지 않는 메뉴는 POS 메뉴 연결에서 '제외'로 둔다.
  - 기본 메뉴 레시피에는 전체 주문(`ALL`) 줄이 한 줄 이상 있어야 한다. 주문 유형 전용 줄만 있으면 400 (주문 유형을 모르는 판매는 `ALL` 줄만 쓰므로 그 판매가 `NEEDS_FIX` 가 되고, 매장 기준 원가도 비게 된다).
  - 옵션 레시피는 기본 레시피 대비 증감량이다. 빈 목록으로 저장하면 옵션 레시피를 지운다 (재료 변화 없음).
  - 기본 레시피 + 옵션 1개를 주문 유형(매장 / 포장 · 배달)마다 더해 음수가 되는 품목이 있으면 400. 옵션을 저장할 때는 지금 기본 레시피와, 기본 레시피를 저장할 때는 지금 옵션들과 맞춰 본다. 0이 되는 것은 된다 (예: 디카페인 변경의 원두 −18).
  - 옵션 여러 개 · 수량 2 이상을 함께 고른 판매에서 생기는 음수는 저장할 때 막을 수 없어서 판매 차감이 `NEEDS_FIX` 로 둔다.
- 주문 유형 전용 줄(매장 `DINE_IN` / 포장 · 배달 `TAKEOUT_DELIVERY`, 예: 포장 컵 · 뚜껑)은 그 주문 유형의 사용량 · 원가에 더한다 (#313 결정 A, #357). 판매 주문 유형과의 대응은 [계약 표](#도메인-사이-메서드-계약)의 `usageOf(…, orderType, at)` 와 같다.
  - 메뉴 원가(`MenuCostService`, 원가 화면 · 메뉴 개선 추천 · 쿠폰 · 신메뉴 참고 판매가)는 **매장 기준**(`ALL` + 매장 줄)이다. 포장 · 배달 원가(`ALL` + 포장 · 배달 줄)는 응답의 `takeout` 에 참고로 준다 (레시피가 없으면 `null`, 포장 줄에만 단가가 없으면 `takeout.status = MISSING_COST`).
  - 재고 운영 기준은 최근 28일 주문 유형별 판매 비율로 기본 메뉴의 매장 · 포장재 사용량을 섞는다 (#428, 위 [재고 계산](#재고-계산) 17).

## 신메뉴 추천

AI 신메뉴 추천 · 바로 추가(UF-16 2 ~ 5단계, 구현-4-5, #133)다. 화면 API는 `/api/stores/{storeId}/menus/new-menu-suggestions` (시작 · 목록 · 상세 · `…/{suggestionId}/menus` 메뉴 추가하기)와 `/menus/settings` (목표 원가율)이다. Python 과 주고받는 모양은 [계약 예시](../../contracts/new-menu/README.md)에 있다.

1. 작업은 `NEW_MENU_SUGGEST`, 업무 키 `new-menu:store:{storeId}` 로 시작한다 (매장당 진행 중 하나, 같은 업무가 진행 중이면 그 작업을 200). 입력은 모두 선택이고 작업 입력에 칸마다 따로 담는다 ([계약 예시](../../contracts/new-menu/README.md#작업-입력-jobinputjson)).
   - `focus`: 요청사항 (앞뒤 공백을 지운 100자 안, 비면 `null`).
   - `direction`: `STOCK`(남은 재료 먼저 쓰기) · `TREND`(요즘 뜨는 메뉴). 없으면 `focus` 만 받는 이전 방식이고, 다른 칸을 보내면 400 이다.
   - `menuGroup`: `DRINK` · `FOOD`. `direction` 이 있으면 필수다.
   - `STOCK`: `itemIds` 1~3개 필수. 중복 없이, 이 매장의 사용 중 원재료(`INGREDIENT`)만 받는다. 재고가 0 이하로 확인된 품목은 400 이다 (재고를 모르는 품목은 받는다). `keyword` 를 보내면 400.
   - `TREND`: `keyword` 1개 선택 (20자 안). `itemIds` 를 보내면 400.
   - 400 은 작업을 만들지 않고, `message` 에 사장님이 고칠 내용을 준다.
   - 진행 중 작업 조회(`GET …/new-menu-suggestions/running-job`, #574): 같은 업무 키로 진행 중인 작업을 `{ runningJob }` 으로 준다 (없으면 `null`). 화면은 다시 들어왔을 때 이 작업을 이어서 조회한다. 남의 매장은 403
2. **한 작업 = 후보 1개 = `MENU` 제안 1개.** 제안 버전마다 다른 후보라서 목록에는 대체됨(`SUPERSEDED`) 버전도 넣는다.
   - 제안 저장 전 확인은 [도메인 사이 메서드 계약](#도메인-사이-메서드-계약)의 `checkNewMenuSuggestion` 이다. 고른 재료는 AI 가 보낸 값이 아니라 작업 입력(`itemIds`)으로 본다. 이름만 적은 줄도 검증이 매장 품목으로 찾으면 쓴 것으로 본다.
   - 상세 · 목록은 시작할 때 고른 조건을 준다 (#480): 상세 `direction` · `menuGroup` · `selectedItems`(`[{ itemId, itemName }]`, 추천 당시 이름) · `keyword`, 목록 `direction` · `menuGroup`. 값은 근거(`evidence`)의 같은 이름 칸에서 읽는다 (AI 가 작업 입력에서 옮겨 적는다, #481). 칸이 없는 이전 추천은 `null` · 빈 목록이다.
3. 맥락(`menu-suggest-context`)은 사용 중 품목 · 단가(모르면 `null`), 모든 기본 메뉴(판매 중지 · 삭제 포함)와 지금 레시피, 매장의 모든 메뉴 분류와 음료 · 푸드 구분(`categories`, 메뉴가 없는 분류 포함), 어제까지 최근 28일 vs 그 앞 28일의 인기 · 부진([메뉴 분석](#메뉴-분석) 재사용, 받은 날이 없으면 `null`), 부족한 자료 코드(`dataGaps`)다. 품목마다 지금 추정 재고(`stock`, [`InventoryStockService.currentStocks`](#도메인-사이-메서드-계약), 기준점이 없으면 `null`)도 준다. `STOCK_NOT_PROVIDED` 는 사용 중 품목의 `stock` 이 **모두** `null` 일 때만 온다 (#234). 일부만 `null` 이면 코드가 오지 않고, AI 가 그 품목만 "재고 모름" 으로 표시한다. 음수 재고도 제공된 것으로 본다 (모름이 아니라 확인 필요다). 사용 중 품목이 0개면 코드를 보낸다 (`allMatch` 는 빈 목록에서 `true`, 어차피 3개 미만이라 AI 가 `INSUFFICIENT_DATA` 로 끝낸다). 단가(`MISSING_UNIT_COST`, 하나라도 없으면)와 기준이 다른 이유는 재고는 품목마다 따로 표시할 수 있기 때문이다.
4. 트렌드(`trends`)는 AI 가 추천 **전에** 고른 방향 키워드 1 ~ 5개를 네이버 데이터랩에서 주별로 조회한다 (`MenuSearchTrendService`, #182). 기간은 오늘 전의 가장 가까운 일요일에 끝나는 12주(월 ~ 일)다. 주 중간에서 자르면 첫 주 · 마지막 주가 며칠짜리 조각이라 관심도가 떨어진 것처럼 보인다. 키가 없거나 외부 오류면 HTTP 200 · `available: false` 로 주고 추천은 계속한다. AI 는 조회 결과를 보고 메뉴를 추천하고, 추천 이유 글에는 트렌드를 숫자 없이 방향만 쓴다. 관심도 숫자(0 ~ 100 상대 검색 관심도)는 화면이 `evidence.trends` 로 따로 보여 준다.
5. 금액은 서버가 상세를 줄 때 지금 품목 · 단가로 다시 검증 · 계산한다. AI 가 만든 금액은 쓰지 않는다.
   - 원가 상태 `costStatus`: `COMPLETE` · `NEW_ITEMS`(새 재료) · `MISSING_COST`(단가 없음) · `INVALID`(재료 연결 · 단위 문제). `COMPLETE` 가 아니면 원가 · 추천 판매가는 `null` 이다.
   - **추천 판매가 = 원가 ÷ (목표 원가율 / 100), 100원 단위 반올림 (최소 100원).** 목표 원가율은 매장별 `menu_setting.target_cost_rate`(0 초과 100 이하), 없으면 30% 이고 `targetCostRateDefault: true` 로 알린다. 같은 카테고리 기존 메뉴(삭제 · 판매 중지 제외)의 가격 범위를 함께 준다.
6. 메뉴 추가하기는 승인 대기 없이 메뉴(`source = AI_SUGGESTED`)와 레시피를 **한 트랜잭션**으로 저장하고 제안의 `added_menu_id` 를 채운다. 결정 전 제안이면 레시피 저장과 같이 확인 완료(`ACKNOWLEDGED`)가 된다. 레시피 규칙은 [메뉴 · 레시피](#메뉴--레시피)와 같고, 레시피 행에는 그 제안이 `suggestion_id` 로 연결된다 (#78). 레시피 저장이 실패하면 메뉴도 남지 않는다.
   - 업무 키 · 제안 행을 먼저 잠가서 동시에 눌러도 메뉴는 하나만 생긴다. 이미 추가한 제안이면 그 메뉴를 200 으로 준다 (처음은 201).
7. 추천 · 추가만으로 기존 메뉴 · 레시피 · 판매가 · 재고 · 발주 · POS 를 바꾸지 않는다. 메뉴 개선 추천은 [메뉴 개선 추천](#메뉴-개선-추천)에 있다. 세트 추천은 이 범위가 아니다 ([현재 범위 밖](#현재-범위-밖)).

## 메뉴 개선 추천

원가 · 이익이 나빠진 메뉴의 AI 개선 방향 추천(UF-16 2단계, 구현-4-5, 결정 #122 · #185)이다. 판매량 부진은 다루지 않는다 (쿠폰 추천이 다룬다). 화면 API는 `GET /api/stores/{storeId}/menus/improve-candidates`(후보), `/menus/{menuId}/improve-suggestions`(시작 · 목록 · `…/{suggestionId}` 상세), `PUT /menus/settings/group-cost-rates`(그룹별 목표 원가율)이다. Python 과 주고받는 모양은 [계약 예시](../../contracts/menu-improve/README.md)에 있다.

1. **목표 원가율 그룹**: 우유 없는 음료(`DRINK`) · 우유 든 음료(`MILK_DRINK`) · 디저트(`DESSERT`). 카테고리 상위 분류가 푸드면 디저트, 음료면 지금 매장 기준 레시피(`ALL` + 매장 줄)에 품목 분류(`item.category`)가 `유제품`인 재료가 있을 때 우유 든 음료다. 카테고리를 등록하지 않은 메뉴는 그룹이 없다.
   - 적용 값: 그룹 값(`menu_setting.*_cost_rate`) → 없으면 매장 기본값(`target_cost_rate`) → 없으면 30%. 서버 기본값을 쓰면 `targetCostRateDefault: true`.
   - 그룹 값 저장은 세 칸을 한 번에 바꾼다 (보내지 않은 칸은 비운다). 기본값 저장(`PUT /menus/settings`)은 그룹 값을 건드리지 않는다. 신메뉴 추천은 매장 기본값만 쓴다.
2. **후보**: 판매 중인 기본 메뉴(삭제 · 판매 중지 제외, 품절은 포함) 중 하나라도 맞으면 후보다.
   - 지금 원가율 > 적용 목표 원가율 (`COST_RATE_OVER_TARGET`)
   - 1개당 이익(판매가 − 원가)이 28일 전보다 10% 이상 줄었다 (`PROFIT_DROPPED`). 28일 전 이익 = 그때 판매가(가격 변경 기록 `menu_price_history` 로 되짚는다) − 그때 레시피 × 그때 단가. 그때 원가를 계산할 수 없거나, 그 뒤에 만든 메뉴거나, 그때 이익이 0 이하면 비교하지 않는다 (`null`).
   - 판단은 반올림 전 값으로 한다 (원가 × 100 > 목표 × 판매가, (지금 이익 − 그때 이익) × 100 ≤ −10 × 그때 이익). 원가율 · 증감률의 소수 첫째 자리 반올림은 표시용이다.
   - 원가는 [메뉴 · 레시피](#메뉴--레시피) 원가 계산(`MenuCostService.getCost`)과 같다. 레시피 없음 · 단가 없음 · 판매가 0 이하인 메뉴는 판단하지 않고 `excluded` 로 이유(`NO_RECIPE` · `MISSING_COST` · `NO_PRICE`)와 함께 준다.
   - 정렬은 목표 원가율을 많이 넘은 순 → 이익이 많이 줄어든 순 → 메뉴 번호.
3. **작업**: `MENU_IMPROVE_SUGGEST`, 업무 키 `menu-improve:menu:{menuId}` (메뉴마다 진행 중 하나, 같은 업무가 진행 중이면 후보 검사보다 먼저 그 작업을 200). 입력은 `menuId` 뿐이다. 지금 후보가 아닌 메뉴 · 옵션 · 삭제 · 판매 중지 · 원가를 계산할 수 없는 메뉴는 400, 없는 메뉴는 404 로 시작하지 않는다.
   - 진행 중 작업 조회(`GET …/menus/{menuId}/improve-suggestions/running-job`, #574): 같은 업무 키로 진행 중인 작업(매일 05:00 자동 시작 포함)을 `{ runningJob }` 으로 준다 (없으면 `null`). 메뉴는 확인하지 않아 없는 · 다른 매장 메뉴도 `null` 이다. 화면은 후보 메뉴마다 물어 진행 중 작업을 이어서 조회한다. 남의 매장은 403
4. 맥락(`menu-improve-context`)은 대상 메뉴의 지금 / 28일 전 원가 · 이익(규칙 2와 같은 계산), 지금 레시피 재료별 지금 / 28일 전 단가(28일 전 레시피에 없던 재료도 그때 단가가 있으면 준다), 모든 기본 메뉴 이름(판매 중지 · 삭제 포함)이다. 그사이 원가를 계산할 수 없게 됐으면 409 다.
5. **한 작업 = `MENU` 제안 1개.** `payload` 는 `menuId` · 개선 방향 글(`direction`, 1 ~ 1000자) · 새 이름 제안(`suggestedName`, 없으면 `null`)이다. 레시피 변경 · 판매가 숫자는 제안하지 않는다.
   - 저장 전 확인(`MenuImproveCheckService.checkSuggestion`, 에이전트 제안 저장이 부른다): 작업의 메뉴와 다름 · 개선 방향이 비었거나 1000자 초과 · 새 이름이 빈 글 · 100자 초과 · 지금 이름이나 다른 기본 메뉴(판매 중지 · 삭제 포함) 이름과 같음(띄어쓰기 · 영문 대소문자 무시)이면 400.
6. 상세는 원가 · 이익을 **지금** 레시피 · 단가 · 목표 원가율로 다시 계산하고 **참고 판매가 = 지금 원가 ÷ (적용 목표 원가율 / 100), 100원 단위 반올림** ([신메뉴 추천](#신메뉴-추천) 5와 같은 계산)을 준다. 원가를 계산할 수 없게 됐으면 `current` · 참고 판매가는 `null` 이고 `excludedReason` 에 이유가 있다. 추천 당시 값은 `evidence` 에 그대로 있다.
7. 추천 · 확인만으로 메뉴 · 레시피 · 판매가 · 재고 · POS 를 바꾸지 않는다. 승인 대기도 없다. 수정은 사장님이 메뉴 관리(UF-15)에서 직접 한다.
   - 처리할 결정이 없으므로 [제안 목록](#ai-작업--제안-조회)(홈 · 제안 전체보기 · 알림), AI 분석에 넘기는 결정 대기 제안, 홈 AI 운영 분석의 오래됨 판단(제안 마지막 변경 시각)에 넣지 않는다. 업무 키 앞부분은 `MenuImproveCheckService.WORKFLOW_KEY_PREFIX` 하나로 정한다. 상태는 `PENDING` 그대로이고, 메뉴 개선 추천 화면(`…/improve-suggestions`)에서만 본다.
8. **정기 자동 생성**(#193, `MenuImproveAutoJob`): 매일 05:00 (한국 시간) 기본 메뉴가 있는 모든 매장의 후보를 규칙 2 순서대로 보고, 새로 추천할 메뉴만 **매장당 3개까지** 시작한다 (규칙 3의 작업).
   - 정기 작업 스레드를 붙잡지 않게 전용 스레드에서 돈다. 서버가 여러 대여도 같은 회차는 한 번만 돈다 (ShedLock `menuImproveAuto`, 일찍 끝나도 30분 잠금 유지, 최대 50분).
   - 새로 추천할 메뉴 = 받은 추천이 없거나, 마지막 추천의 `evidence.target` 과 지금의 원가 · 목표 원가율이 다른 메뉴. 진행 중인 메뉴는 건너뛴다.
   - 정기 작업이라 요청자가 없다(`requested_by_member_id = null`). 맥락(규칙 4)은 작업 행의 매장 · `menuId` 로 만든다. AI 서비스가 설정되지 않았으면 시작하지 않는다. `app.menu.improve-auto-job-enabled` (기본 `true`)로 끄고 켠다.
   - 화면은 후보 메뉴에만 AI 메뉴 개선 버튼을 제공한다. 받은 추천을 먼저 읽고 없는 메뉴만 사용자의 명시적 선택으로 수동 시작 API(규칙 3)를 호출한다. 정기 생성과 같은 업무 키로 진행 중 작업은 재사용한다. 추천 확인만으로 메뉴·판매가를 바꾸지 않는다.

## 메뉴 분석

메뉴 탭의 인기 · 부진 메뉴 분석(UF-16 1단계, 구현-4-4, #116)이다. API는 `GET /api/stores/{storeId}/menus/analysis?from=&to=&category=&group=` 다. `group`(`DRINK` · `FOOD`)은 등록한 카테고리로 거르고, 등록하지 않은 카테고리의 메뉴는 빠진다. 판매 변화를 특정 추천의 성과로 연결하지 않는다.

1. 기간은 시작일 · 종료일을 포함해 1 ~ 366일이다. 비교 기간은 **바로 앞 같은 길이**다 (11-18 ~ 11-24 → 11-11 ~ 11-17).
2. 판매는 매출 쪽 `sumByPosMenu` 로 받고, POS 메뉴 코드를 **지금 기본 메뉴 연결**(`resolveBaseMenus`)로 앱 메뉴에 묶는다 ([매출 집계](#매출-집계) 11). 판매 줄의 `menu_id` 는 쓰지 않아서 연결을 바꾸면 지난 판매도 새 메뉴로 센다. 같은 앱 메뉴에 연결된 코드가 여럿이면(POS 연동이 둘 등) 더한다.
3. 판매량 = Σ(수량 − 취소 수량), 매출은 매출 집계 1 · 2 (메뉴별 합을 원 단위로 반올림). 옵션 판매는 따로 세지 않는다.
4. 행은 이 매장의 기본 메뉴다. 판매가 없으면 0 이고, 비활성(`INACTIVE`) · 삭제된 메뉴는 기준 · 비교 기간에 판매가 있을 때만 넣는다. 정렬은 판매량 → 매출 → 메뉴 번호, 순위는 판매량이 같으면 같다 (1, 1, 3).
5. 증감률 = (기준 − 비교) ÷ 비교 × 100 (소수 첫째 자리). **기준 · 비교 기간을 모두 받았을 때만** 계산한다. 어느 한쪽이라도 받지 못한 날이 있거나 비교 기간 판매가 0 이면 `null`. 매출 비중은 메뉴 행 매출 합 중 비중이다 (분류로 거르면 거른 메뉴 기준).
6. **받지 못한 날은 0 이 아니다** (매출 집계 10). 기준 기간에 받은 날이 하나도 없으면 판매량 · 매출 · 합계 · 순위는 `null`, 비교 기간도 같다. 두 기간을 모두 받았는지(`received` · `previousReceived`)와 받은 범위를 함께 준다.
7. **인기 메뉴** = 대상 중 판매량 상위 3개(판매량 0 제외), **부진 메뉴** = 대상 중 증감률이 음수인 것을 많이 줄어든 순으로 3개.
   - 대상(`eligible`)이 아닌 이유(`excludedReason`, 앞에서부터 본다): `DELETED`(삭제됨) · `NOT_ON_SALE`(비활성) · `OFF_SEASON`(기준 기간이 걸친 달 중 시즌 판매 기간 밖인 달이 있음) · `NOT_RECEIVED`(기준 또는 비교 기간에 받지 못한 날이 있음) · `RECENTLY_LAUNCHED`(출시 직후, 아래) · `NO_PREVIOUS_SALES`(비교 기간 판매 없음. 판매 기록 첫 14일 안에 처음 팔린 메뉴 · 비교 기간에만 안 팔린 시즌 메뉴 등). 품절(`SOLD_OUT`)은 대상이다.
   - **출시 직후**(#311): 비교 기간 시작일이 첫 판매일 + 14일보다 앞이면(비교 기간에 첫 판매일 ~ +13일이 걸리면) 대상이 아니다. 출시 초반에 몰린 판매와 비교해 부진으로 잡히거나 증감률이 튀지 않게 하려는 것이다.
   - 첫 판매일 = 그 메뉴에 **지금 연결된** POS 코드들의 첫 판매 영업일 중 가장 이른 날 (모두 취소된 줄은 빼고, 매출 쪽 `firstSoldByPosMenu`). 응답 행의 `firstSoldDate` 로 준다 (판매 기록이 없으면 `null`).
   - 판매 기록 첫 14일 안(매장 첫 판매 영업일 ~ +13일)에 처음 팔린 메뉴는 출시 직후로 보지 않는다. POS 를 연결하기 전부터 팔던 메뉴인지 알 수 없어서다.
8. 앱 메뉴에 연결되지 않은 POS 코드는 `unlinked` 로 따로 준다 (기준 기간 판매량 · 매출 · 마지막 POS 이름). 기본 메뉴 행이 `EXCLUDED` 면 제외, 그 밖은 미연결이다. 순위 · 합계 · 인기 · 부진에는 넣지 않고, 카테고리 · 상위 분류로 거르면 빈 목록이다.
9. 오류는 `{ code, message }` 다. 시작일이 종료일보다 늦으면 `400 INVALID_PERIOD`, 366일을 넘으면 `400 PERIOD_TOO_LONG`, `from` · `to` 없음 · 형식 오류는 `400 INVALID_REQUEST`, 남의 매장은 `403 FORBIDDEN` 이다 (`MenuAnalysisExceptionHandler`).
10. 날씨별 판매는 하지 않는다 ([현재 범위 밖](#현재-범위-밖)).

## 판매 수집 완료일

수요 예측이 덜 받은 판매를 0으로 보지 않도록 연동 도메인이 제공하는 서버 내부 계약이다 (#296).

1. `integration.sync_state.order.completeThrough`는 해당 연동에서 판매를 빠짐없이 받은 마지막 한국 날짜다. 판매가 없던 날도 확인한 연속된 수집 범위에 포함한다. 날짜 모양은 [DB 계약](db.md#품목--연동)을 따른다.
2. 매장 완료일은 해제하지 않은 모든 POS(`TOSS_PLACE`, 상태 `CONNECTED` · `ERROR` · `EXPIRED`)의 완료일 중 가장 이른 날이다. `DISCONNECTED` · 금융 · 공급처 연동은 제외한다. 대상이 없거나 하나라도 완료일이 없거나 잘못됐거나 오늘·미래 날짜면 `Optional.empty()`다. `last_synced_at`이나 판매 건수로 추정하지 않는다.
3. 기록 메서드는 수집기가 해당 날까지 모든 페이지를 받고 모든 판매 저장이 커밋된 뒤에만 부른다. 일부 페이지만 받았거나 저장이 실패했으면 완료일을 갱신하지 않는다. 일반 판매 저장 호출만으로 수집 완료를 알 수 없다.
4. 기록은 `REQUIRES_NEW` 트랜잭션에서 연동 행을 잠그고 최신 값을 읽어 처리한다. 호출하는 쪽은 판매 저장을 먼저 커밋하고 연동 행 잠금을 잡지 않는다. 이 트랜잭션에만 `lock_timeout = 3s`를 적용하며 잠금 획득 시도마다 대기를 제한한다. 시간 초과면 기록을 롤백하고 잠금 예외를 호출자에게 전달한다. 확인된 완료일은 역행하지 않으며 같은 날짜·오래된 날짜로 다시 불러도 변경하지 않는다. 기존 값이 잘못됐거나 오늘·미래면 확인된 과거 완료일로 교체할 수 있다.
5. 다른 매장·없는 연동·POS가 아닌 연동은 `400 INTEGRATION_INVALID_POS`, 완료일이 null·오늘·미래면 `400 INTEGRATION_INVALID_COMPLETE_THROUGH`다. 매장 소유권은 호출하는 쪽이 확인한다. 해제 후 늦게 끝난 수집의 완료 기록도 받지만 매장 완료일 집계에서는 제외한다.
6. 기존 `sync_state`의 다른 수집 종류와 `order`의 다른 키를 보존한다. `last_synced_at`과 연동 상태는 바꾸지 않는다. `Integration`은 바뀐 칸만 UPDATE해 먼저 읽어 둔 엔티티의 다른 칸을 저장해도 그사이 커밋된 완료일을 덮지 않는다. 조회는 수요 예측 입력(`AgentForecastInputService.build`)이 부른다. `PosSalesSyncService`는 토스 주문 목록의 모든 커서 페이지와 판매 저장 성공을 확인한 뒤 어제를 기록한다.

## 토스 POS 연결 · 해제

사장님이 토스플레이스 가맹점을 매장에 연결하고 해제한다 (UF-03 1 · 2 · 8단계, #351). 토스 Open API 는 앱 하나의 키(`x-access-key` · `x-secret-key`)로 모든 가맹점을 부르고, 가맹점이 토스에서 우리 앱을 "사용"으로 켜야 그 가맹점을 부를 수 있다. 그래서 연동에는 가맹점 ID(`merchantId`)만 둔다.

1. 연결: `POST /api/stores/{storeId}/integrations/toss-place` `{ merchantId }` → 201 `IntegrationConnectionResponse`. 내 매장만(`checkOwner`). `merchantId` 는 토스 매장 ID 숫자(18자리까지, 0으로 시작하지 않음)이고, POS 로그인용 매장고유번호 10자리와 다른 값이다. 모양이 틀리면 400.
2. 토스 `GET /merchants/{merchantId}` 로 확인한다. DB 트랜잭션 밖에서 부르고, 실패하면 아무것도 저장하지 않는다.
   | 토스 응답 | 우리 응답 |
   |---|---|
   | 200, `resultType` `SUCCESS`, `success.id` = `merchantId`, `success.businessNumber` = 이 매장 사업자번호 | 저장 |
   | 200 인데 `businessNumber` 가 이 매장 사업자번호와 다르거나 없음 | 403 `INTEGRATION_TOSS_NOT_OWNER` "이 매장과 사업자번호가 같은 토스 가맹점만 연결할 수 있어요" |
   | 403 (앱 사용 안 켬, `4030`) | 403 `INTEGRATION_TOSS_APP_NOT_ENABLED` "토스 POS 에서 난소공 앱 사용을 켜 주세요" |
   | 404 · 400 | 404 `INTEGRATION_TOSS_MERCHANT_NOT_FOUND` "가맹점 ID 를 확인해 주세요" |
   | 연결 실패 · 5xx · 401 · 429 · 응답 모양이 틀림 · 다른 가맹점 정보 | 503 `INTEGRATION_TOSS_UNAVAILABLE` |
   | (앱 키 미설정) | 503 `INTEGRATION_TOSS_NOT_CONFIGURED`. 서버는 뜬다 |
   - **가맹점 주인 확인 (#353)**: 토스에서 앱 사용을 켠 가맹점은 우리 앱 키로 누구나 조회돼서, 남의 매장이 `merchantId` 를 먼저 연결해 선점할 수 있다. 그래서 가맹점 사업자번호(숫자만, 대시 · 공백은 뺀다)가 이 매장의 사업자번호(가입 때 국세청 진위확인 · 매장 전체 UNIQUE)와 같아야 연결한다. 로컬 목업은 사업자번호가 가짜(`0000000000`)라 확인하지 않는다.
   - 매장 정보의 대표자 · 전화번호는 읽지 않는다. 사업자번호는 위 비교에만 쓰고 저장 · 로그 · 응답하지 않는다. 토스 응답 원문 · 키는 오류 · 로그에 넣지 않는다.
3. 저장: `external_store_id` = `merchantId`, `auth_ref` = `env:TOSSPLACE_ACCESS_KEY` (앱 키가 있는 위치. 연동마다 저장할 비밀값이 없다).
   - 해제하지 않은 같은 `merchantId` 연동이 있으면 이 매장 · 다른 매장 모두 409 `INTEGRATION_TOSS_ALREADY_CONNECTED` 이고 토스를 부르지 않는다.
   - **이 매장이 해제한 같은 `merchantId` 행이 있으면 새 행을 만들지 않고 그 행을 다시 연결한다** (`CONNECTED`, `connected_at` 새로, `disconnected_at` 비움). `integration_id` 가 그대로라 지난 판매 · POS 메뉴 연결이 이어진다. `UNIQUE (provider, external_store_id)` 가 해제한 행에도 걸리기 때문이다. 다른 매장이 해제한 `merchantId` 는 409.
   - 같은 가맹점을 동시에 연결하면 하나만 저장되고 나머지는 409.
4. 저장과 같은 트랜잭션에서 `PosIntegrationConnectedEvent` 를 발행한다 → 커밋 뒤 POS 메뉴를 한 번 불러온다 ([POS 메뉴 연결](#pos-메뉴-연결) 10). 응답은 불러오기가 끝난 뒤 간다. 불러오기가 실패해도 연결은 그대로다.
5. 해제: `POST /api/stores/{storeId}/integrations/{integrationId}/disconnect` → 200. 내 매장의 토스 연동 · [쇼핑몰 연결](#쇼핑몰-연결)만 (다른 매장 연동 번호는 404, 그 밖의 종류는 400 `INTEGRATION_NOT_TOSS_PLACE`). `status` = `DISCONNECTED`, `disconnected_at` 을 남긴다. 행 · 지난 판매 · POS 메뉴 연결은 지우지 않는다. 이미 해제했으면 그대로 200.
   - 해제하면 POS 메뉴 정기 불러오기 · [판매 수집 완료일](#판매-수집-완료일) 계산에서 빠진다.
6. 화면: 설정 > 연동 > POS 서비스 연동(`/settings/integrations`)의 토스 POS 카드. 해제하지 않은 연동이 없으면 가맹점 ID 를 넣어 연결하고, 연결되면 POS 메뉴 연결 화면으로 이어 준다. 연결돼 있으면 상태 · 가맹점 ID · 최근 동기화와 해제 버튼을 보여 준다.
7. 토스 호출은 `tossPlaceRestClient` 다 (주소 `app.external.tossplace-base-url`, 키 `TOSSPLACE_ACCESS_KEY` · `TOSSPLACE_ACCESS_SECRET`). 로컬은 목업이고 목업에는 가짜 키만 보낸다. POS 메뉴 불러오기도 이 클라이언트를 쓴다 (#344). 시뮬레이터용 `posRestClient`는 연결 상태 확인(`/api/ping`)에만 남기고, 판매도 토스로 옮긴 뒤(#352) 없앤다. 쿠폰은 POS 플러그인으로 옮겼다 (#393).

## 쇼핑몰 연결

제휴 쇼핑몰(데모 쇼핑몰 새벽곳간 · 한바구니)에 "난소공과 연결하기"(OAuth 흉내)로 연결한다 (#465, #457 결정 11). 실행기가 사장님 계정으로 상품 조회 · 주문서 만들기를 하려면 쇼핑몰 로그인이 필요하기 때문이다. 쇼핑몰 ↔ Spring · 실행기 ↔ Spring 모양은 [contracts/mall-connect](../../contracts/mall-connect/README.md)에 있다.

1. 대상은 설정 `app.purchase.partner-malls` 의 쇼핑몰이다 (`key` · `name` · `base-url` 사장님 브라우저용 · `server-base-url` Spring 이 토큰을 받는 주소, 비면 `base-url`). 설정에 없는 `mallKey` 는 404 `INTEGRATION_MALL_NOT_FOUND`. 비밀값(`app.mall-connect.client-secret`) · 화면 주소(`redirect-base-url`) · 쇼핑몰 `base-url` 이 없으면 연결 시작 · 콜백은 503 `INTEGRATION_MALL_NOT_CONFIGURED` (서버는 뜬다).
2. 목록: `GET /api/stores/{storeId}/integrations/malls` → 제휴몰 순서대로 `[{ mallKey, mallName, baseUrl, integrationId, status, accountRef, connectedAt, tokenExpiresAt }]`. `baseUrl` 은 사장님 브라우저가 여는 쇼핑몰 주소(설정 `base-url`, 끝의 `/` 없음, 비면 null)다. 품목 화면이 상품을 찾으러 그 쇼핑몰을 열 때 쓴다. 내 매장만(`checkOwner`). `status` 는 `NOT_CONNECTED`(연결한 적 없음 · 끊음, 끊었으면 `integrationId` 는 남는다) · `CONNECTED` · `EXPIRED`. 연결 중인데 `token_expires_at` 이 지났거나 Redis 값이 없어 보이면, 행을 잠그고 지금 값으로 다시 확인한 뒤에만 `EXPIRED` 로 바꾼다 (그사이 다시 연결된 것을 만료시키지 않게). 토큰 · `auth_ref` 는 주지 않는다.
3. 연결 시작: `POST …/integrations/malls/{mallKey}/connect-requests` → 201 `{ authorizeUrl, expiresAt }`. state(32바이트 랜덤)를 Redis `integration:mall-connect:{sha256(state)}` 에 `{ memberId, storeId, mallKey }` 로 10분(`state-ttl`) 둔다. `authorizeUrl` = `{base-url}/connect/authorize?client_id=nansogong&redirect_uri={redirect-base-url}/settings/integrations/malls/{mallKey}/callback&state=…&return_url={redirect-base-url}/`. `return_url` 이 결제 뒤 돌아갈 주소의 등록이다.
4. 콜백: `POST …/integrations/malls/{mallKey}/connections` `{ state, code }` → 200 목록의 한 줄.
   - state 는 `GETDEL` 로 한 번만 소비한다. 없음 · 만료 · 이미 씀 · 다른 회원 · 매장 · 쇼핑몰이면 400 `INTEGRATION_MALL_INVALID_STATE`.
   - 쇼핑몰 `POST /api/connect/token` 으로 code 를 바꾼다 (트랜잭션 밖, 연결 3초 · 읽기 5초). 쇼핑몰 400 → 400 `INTEGRATION_MALL_CODE_REJECTED`. 401 · 5xx · 연결 실패 · 모양 틀림 · 이미 지난 `expiresAt` → 503 `INTEGRATION_MALL_UNAVAILABLE`, 아무것도 저장하지 않는다.
   - 행: `provider = SUPPLIER`, `external_store_id = {mallKey}:store:{storeId}`, `external_user_ref = accountRef`, `token_expires_at`, `auth_ref = redis:integration:mall-token:{storeId}:{mallKey}` ([DB 규칙](db.md#품목--연동)). 같은 매장 · 쇼핑몰 행이 있으면(끊은 행 포함) 잠그고 다시 연결한다 (`integration_id` 유지). 처음 연결이 동시에 오면 유일 제약에 걸린 쪽이 먼저 만든 행을 잠그고 다시 연결한다.
   - Redis `integration:mall-token:{storeId}:{mallKey}` 에 AES-256-GCM 암호문을 둔다 (키 `CREDENTIAL_ENCRYPTION_KEY`, AAD = `{storeId}:{mallKey}`, TTL = `expiresAt − 지금`). **행 저장과 Redis 저장은 같은 행 잠금 안에서 한다** (행을 잠그거나 만들고 → Redis → 행 → 커밋). 그래서 커밋된 `CONNECTED` 행에는 항상 그 행의 계정 토큰이 있고, 동시에 다시 연결해도 DB 계정과 토큰 계정이 어긋나지 않는다 (#496 리뷰). Redis 저장이 실패하면 행은 바뀌지 않고 503. 복호화할 수 없는 값(키가 바뀜 · 변조)은 지우고 없는 것으로 본다.
5. 끊기: 기존 `POST /api/stores/{storeId}/integrations/{integrationId}/disconnect` ([토스 POS 연결 · 해제](#토스-pos-연결--해제) 5). `DISCONNECTED` 로 바꾸고 같은 행 잠금 안에서 Redis 연결 토큰을 지운다 (커밋 뒤에 지우면 그사이 다시 연결한 새 토큰까지 지운다). 쇼핑몰은 토큰을 취소하지 못하므로 끊기 = 더는 실행기에 넘기지 않는 것이다.
6. 실행기: `GET /executor/commands/{commandId}/mall-session` + `X-Command-Token`. 명령 전용 토큰([`PurchaseCommandTokenService`](#도메인-사이-메서드-계약))이 정한 매장 · 쇼핑몰의 토큰만 준다 (`sessionTokenFor`). 401 `INVALID_COMMAND_TOKEN`, 409 `MALL_AUTH_REQUIRED` · `MALL_SESSION_EXPIRED` → 실행기는 `NEEDS_AUTH` 로 보고한다. `/executor/**` 는 전용 보안 체인이라 사용자 JWT · 내부 토큰으로 들어올 수 없다.
7. 화면: 설정 > 연동 > **외부 쇼핑몰 연동**(`/settings/integrations/malls`)에 쇼핑몰마다 카드(연결하기 · 다시 연결 · 연결 끊기)를 둔다. POS 는 설정 > 연동 > POS 서비스 연동(`/settings/integrations`)으로 따로 둔다. 설정 목록에는 연결 수(예: `1/2 연결`)를 보여 준다. 재연결 요청은 알림 기능이 없어 화면으로 안내한다: 카드가 `EXPIRED` 면 "다시 연결 필요"와 [다시 연결], 설정 목록에는 `· 다시 연결 필요`. 콜백 화면은 `/settings/integrations/malls/{mallKey}/callback` 이고, 끝나면 외부 쇼핑몰 연동 화면으로 돌아간다.
8. state · code · 연결 토큰은 DB · 로그 · 예외 메시지 · 응답(실행기 API 제외)에 넣지 않는다. 쇼핑몰 비밀번호는 받지 않는다.

## POS 메뉴 연결

POS 판매 메뉴 · 옵션을 앱 메뉴에 연결한다 (구현-1-14, UF-04 5 · 6단계). 주소는 `/api/stores/{storeId}/integrations/{integrationId}/pos-menu-mappings` 이고, 연결은 POS 연동마다 따로 있다.

1. 연결 행은 **POS 메뉴 불러오기**(`POST …/sync`)와 **판매 저장**이 만든다.
   - 불러오기: 토스 카탈로그 상품(`GET /merchants/{merchantId}/catalog/items`, #344)마다 기본 메뉴 행(옵션 코드 `""`)을, 옵션 선택지마다 (메뉴 코드, 옵션 코드) 행을 둔다.
     - **코드는 이름이다.** 토스 주문 응답에는 상품 · 선택지 id 가 없고 이름(`title`)과 비어 있을 수 있는 `code` 만 와서, 판매 수집(#352)이 같은 코드를 만들 수 있는 값이 이름뿐이다.
     - 상품 `title` → 메뉴 코드 · 이름. 상품 안 `options[]`(옵션 그룹, 예: 온도)의 `choices[]`(선택지, 예: ICE) 하나하나가 옵션이다: 옵션 코드 = `그룹 이름:선택지 이름`(예: `온도:ICE`), 이름 = 선택지 이름 (화면은 코드를 함께 보여 줘서 그룹을 구분한다).
     - 이름 안의 `\` · `:` 는 `\\` · `\:` 로 바꿔 넣는다. 다른 조합이 같은 코드가 되지 않게 한다 (`추가:샷` + `더블` → `추가\:샷:더블`, `추가` + `샷:더블` → `추가:샷\:더블`). 판매 수집도 같은 함수(`PosMenuClient.optionCode`)를 쓴다.
     - 카탈로그 옵션에는 그룹이 늘 있어서 그룹 없이 선택지 이름만으로는 코드를 만들지 않는다. 주문에 그룹이 없을 때의 처리는 실제 주문 응답을 보고 판매 수집(#352)이 정한다.
     - 이름은 앞뒤 공백만 뺀다. 같은 이름의 상품이 여럿이면 한 메뉴로 합치고 옵션을 모은다 (판매에서 구분할 수 없다). 한 메뉴 안 같은 옵션 코드는 하나만 둔다.
     - 토스에서 이름을 바꾸면 새 코드라 미연결 행이 새로 생긴다. 옛 행 · 연결 · 지난 판매는 그대로다.
     - `merchantId` 는 연동의 `external_store_id` 다. 없으면 409.
     - 페이지(`page` 1부터, `size` 100)를 빈 페이지가 올 때까지 읽는다 (토스가 한 번에 100개보다 적게 줘도 빠지지 않게). 상품이 든 페이지가 100개를 넘으면 502.
     - 상품의 `options` 는 없어도 된다. 있는 옵션 그룹의 `choices` 는 토스 계약상 꼭 있는 배열이라 없거나 `null` · 배열이 아니면 502 (빈 배열은 된다).
     - 판매 중지(`SOLD_OUT`) · `enabled=false` 상품 · 선택지도 넣는다 (지난 판매가 그 코드를 쓸 수 있다).
     - 만든 메뉴 · 옵션 코드(이스케이프 포함)가 100자를 넘으면 그 상품 · 선택지만 건너뛰고 로그(코드 길이)를 남긴다. 나머지는 저장한다. 판매 저장도 100자 넘는 코드는 건너뛰어 연결할 수 없는 값이다.
   - 판매 저장: 연결되지 않은 메뉴 · 옵션 코드를 만나면 판매 당시 이름으로 미연결 행을 추가한다 (옵션 이름이 없으면 코드). POS 메뉴 목록에 없고 판매에만 나온 코드도 화면에서 연결할 수 있게 한다. 이미 있는 행은 건드리지 않는다.
2. 새 코드는 `UNMAPPED` 로 추가한다. 이미 있는 행은 POS 이름만 바꾸고 연결 상태 · 메뉴는 그대로 둔다. POS 에서 사라진 메뉴의 행은 지우지 않는다 (지난 판매가 그 코드를 쓴다). 같은 코드를 동시에 불러와도 행은 한 번만 생긴다.
3. POS 호출이 실패하면 503 `POS_MENU_UNAVAILABLE`, 응답 모양이 틀리면(`resultType` 이 `SUCCESS` 아님, 이름 · 옵션 그룹의 `choices` 누락) 502 `POS_MENU_INVALID_RESPONSE` 이고 아무것도 저장하지 않는다 (모든 페이지를 받은 뒤에 저장한다). POS 호출은 DB 트랜잭션 밖에서 한다.
   - 토스 403(앱 사용 꺼짐)은 503 `POS_MENU_TOSS_APP_NOT_ENABLED` "토스 POS 에서 난소공 앱 사용이 꺼져 있어 메뉴를 불러오지 못했어요" 다.
   - 429(호출 제한) · 401 · 5xx · 연결 실패 · 앱 키 미설정은 503 `POS_MENU_UNAVAILABLE` "잠시 후 다시" 다. 원인은 로그에 남긴다 (토스 상태 코드, 타임아웃 · 연결 실패는 예외 종류. 응답 원문 · URL · 키는 남기지 않는다).
   - 연결을 해제한(`DISCONNECTED`) POS 연동은 불러오기를 막는다 (409). 연결 수정은 해제한 뒤에도 된다 (지난 판매의 `NEEDS_FIX` 를 고칠 때 필요).
   - 불러오기가 이름만 바꿀 때 그사이 커밋된 연결을 덮어쓰지 않게, 연결 행은 바뀐 칸만 저장한다 (`@DynamicUpdate`).
4. 기본 메뉴 행은 앱 기본 메뉴에만, 옵션 행은 **그 POS 메뉴가 연결된 앱 메뉴의 옵션**에만 연결한다. POS 메뉴가 연결 전이면 옵션은 연결할 수 없다 (제외는 된다). 옵션 과다 차감 막기([메뉴 · 레시피](#메뉴--레시피))가 같은 기본 메뉴의 옵션끼리만 따지기 때문이다.
5. 기본 메뉴 연결을 바꾸거나 · 풀거나 · 제외하면, 그 POS 메뉴의 옵션 연결 중 새 앱 메뉴의 옵션이 아닌 것은 `UNMAPPED` 로 되돌린다. `EXCLUDED` 옵션은 그대로 둔다. 연결을 바꿀 때는 POS 기본 메뉴 행 → 옵션 행 순서로 잠근다.
   - 응답에 되돌린 옵션 행 번호(`resetOptionMappingIds`)를 준다. 그 옵션이 들어간 판매는 `NEEDS_FIX` 가 되니 화면은 그 옵션 연결로 바로 이어 준다.
6. `EXCLUDED` 는 재고를 쓰지 않는다는 뜻이다. 기본 메뉴면 판매가 `SKIPPED`, 옵션이면 사용량 0 이다 ([판매 → 재고 차감](#판매--재고-차감) 7 · 17).
7. 연결을 바꿔도 이미 `DONE` 인 판매는 다시 계산하지 않는다. 연결 전에 들어와 `NEEDS_FIX` 가 된 판매는 1시간마다 재시도([판매 → 재고 차감](#판매--재고-차감) 24)에서 새 연결로 다시 판정한다 (연결하면 `DONE`, 제외하면 `SKIPPED`). 연결을 저장할 때 바로 다시 차감하지는 않는다. 화면은 "최대 1시간 안에 반영돼요"로 안내한다.
8. 목록의 미연결 행에는 이름이 비슷한 앱 메뉴 후보를 최대 3개 준다 (`pg_trgm` 유사도, 띄어쓰기를 빼고 비교, 비활성 메뉴 제외). 옵션 행은 그 POS 메뉴가 연결된 앱 메뉴의 옵션 중에서만 찾는다. 후보는 제안이고, 연결은 사장님이 고른다.
   - 한 페이지 후보는 쿼리 한 번으로 찾고, 목록 한 페이지는 최대 100행이다 (요청의 `size` 가 더 커도).
9. 연결된 기본 메뉴에는 지금 레시피가 있는지(`recipeReady`)를 함께 준다. 연결해도 레시피가 없으면 판매가 `NEEDS_FIX` 가 된다.
10. 불러오기는 토스플레이스 Open API(`tossPlaceRestClient`, 앱 키 헤더)로 연동의 가맹점 카탈로그를 부른다 (1 참고, #344). 로컬은 목업(`mock/mappings/tossplace.json`, 시뮬레이터와 같은 메뉴 5개)이다. 버튼 말고도 자동으로 불러온다 (#312):
    - **연동 직후**: POS 연동을 연결하는 쪽이 연결 트랜잭션 안에서 `PosIntegrationConnectedEvent(storeId, integrationId)` 를 발행하면, 커밋된 뒤 한 번 불러온다 (롤백하면 안 부른다). [토스 POS 연결](#토스-pos-연결--해제)이 발행한다 (해제한 연동을 다시 연결할 때도).
    - **매일 03:40**: 해제(`DISCONNECTED`)하지 않은 모든 POS 연동을 불러온다 (`PosMenuSyncJob`). 정기 작업 스레드를 붙잡지 않게 전용 스레드에서 돌고, 서버가 여러 대여도 같은 회차는 한 번만 돈다 (ShedLock `posMenuSync`, 일찍 끝나도 30분 잠금 유지, 최대 50분). `app.menu.pos-sync-job-enabled` (기본 `true`)로 끄고 켠다.
    - 요청자가 없어서 회원 권한은 확인하지 않고(`syncWithoutOwnerCheck`), 나머지 규칙(1 ~ 3)은 버튼과 같다. 실패하면 그 연동만 건너뛰고 로그만 남긴다 (아무것도 저장하지 않음, 연결은 그대로). 다음 연동은 계속하고, 다음 날 다시 부른다.
11. 화면은 `/settings/integrations/pos-menus` 다 (#155). POS 연동은 `GET /api/stores/{storeId}/integrations?provider=TOSS_PLACE` 로 고른다 (연결 상태 · 마지막 동기화 시각만, 인증 참조는 주지 않는다). 메뉴 관리 · 메뉴 분석의 'POS 미연결' 안내에서 이 화면으로 이어진다. 오류는 `{ code, message }` 다.

## 토스플레이스 웹훅 수신

토스플레이스가 보내는 웹훅(앱 설치/해제 · 매장 · 카탈로그 · 주문 · 결제)을 받는다 (#353). 주소는 `POST /api/webhooks/tossplace` 이고, 로그인 없이 받는 대신 서명으로 토스가 보낸 것인지 확인한다. 형식은 [토스 웹훅 문서](https://docs.tossplace.com/reference/open-api/webhook.html)를 따른다.

1. 서명: `x-toss-signature` = `v1=` + hex(HMAC-SHA256(웹훅 secret, `{x-toss-timestamp}.{원문 본문}`)). secret 은 토스 개발자센터 웹훅 설정의 "서명 정보"(환경변수 `TOSSPLACE_WEBHOOK_SECRET`)로, 앱 키(`x-access-key` · `x-secret-key`)와 다른 값이다.
   - 서명이 틀리거나 없거나, `x-toss-timestamp`(epoch 밀리초)가 지금과 5분 넘게 차이 나면 401 (`INTEGRATION_WEBHOOK_INVALID_SIGNATURE`).
   - secret 이 설정되지 않았으면 503 (`INTEGRATION_WEBHOOK_NOT_CONFIGURED`). 서버는 뜬다.
   - 본문은 1MB 까지만 받는다. 서명을 확인하기 전에 `Content-Length` 로 먼저 보고, 길이가 없으면 읽으면서 센다. 넘으면 413 (`INTEGRATION_WEBHOOK_TOO_LARGE`).
2. 서명은 맞는데 본문이 JSON 이 아니거나 `id` · `type` 이 없거나, `id` 가 `x-toss-webhook-id` 와 다르면 400 (`INTEGRATION_WEBHOOK_INVALID_PAYLOAD`).
3. 토스는 같은 이벤트를 두 번 이상 보낼 수 있다(최소 한 번 전달). 이벤트 `id` 를 Redis 에 표시해 같은 이벤트는 한 번만 처리한다. 이벤트 순서는 보장되지 않는다.
   - 받으면 `PROCESSING:{시도 토큰}`(5분)으로 표시하고 처리한다. 성공하면 `DONE`(7일)으로 바꾸고, 실패하면 표시를 지워 토스가 다시 보낸 이벤트를 다시 처리한다 (#360 리뷰). 바꾸기 · 지우기는 표시가 아직 그 시도의 토큰일 때만 한다 (#425 리뷰: 5분을 넘긴 앞 시도가 뒤 시도의 표시를 바꾸지 않게, Lua 스크립트로 한 번에).
   - `PROCESSING:` 인 이벤트가 다시 오면 409 (`INTEGRATION_WEBHOOK_IN_PROGRESS`): 앞의 처리가 실패할 수 있어 200 으로 답하지 않는다. 그 밖의 값(`DONE`, 1단계 서버가 남긴 이벤트 종류)이면 200 으로 답하고 건너뛴다.
   - Redis 와 DB 는 한 트랜잭션이 아니라서, 처리가 저장된 뒤 `DONE` 을 남기기 전에 서버가 죽으면 한 번 더 처리할 수 있다. 그래서 웹훅 처리는 두 번 해도 결과가 같아야 한다.
4. 모르는 이벤트 종류 · 연결하지 않은 가맹점의 이벤트도 200 으로 받고 건너뛴다 (토스가 실패로 보고 다시 보내지 않게).
5. 처리 (`IntegrationWebhookHandler`). 요청 안에서 바로 처리하고, 실패하면 503 (`INTEGRATION_WEBHOOK_PROCESSING_FAILED`) 으로 답해 토스가 다시 보내게 한다. 웹훅으로 놓친 것은 매일 정기 작업(메뉴 불러오기 · 판매 수집)이 채운다.
   | 이벤트 | 처리 |
   |---|---|
   | `app.installation.created.v1` | 토스 `GET /merchants/{merchantId}` 로 지금 앱이 설치돼 있는지 묻고, 설치돼 있으면 그 응답의 사업자번호와 같은 매장에 연결한다 ([토스 POS 연결 · 해제](#토스-pos-연결--해제) 3 · 4 와 같은 저장 · 메뉴 불러오기). 토스가 403 · 404(앱을 지움)이거나, 같은 매장이 없거나(가입 전), 이미 연결돼 있거나, 다른 매장이 가진 가맹점이면 아무것도 하지 않는다. 해제한 연동은 이벤트 `createdAt` 이 해제 시각(`disconnected_at`)보다 뒤일 때만 다시 연결한다 (사장님이 직접 해제한 연결을 늦게 온 옛 설치 이벤트가 되살리지 않게, `createdAt` 을 모르면 다시 연결하지 않는다) |
   | `app.installation.deleted.v1` | 토스에 묻고 앱이 지워져 있을(403 · 404) 때만 해제하지 않은 그 가맹점 연동을 해제한다 (5 와 같다) |
   | `catalog.item` · `catalog.category` · `catalog.option` 의 `created` · `updated` · `deleted` (`.v1`) | 그 가맹점 연동의 POS 메뉴 다시 불러오기를 **요청만** 하고 바로 200 (Redis 집합 `integration:menu-sync:requested`, 같은 연동은 하나로 합쳐진다). `PosMenuSyncJob` 이 1분마다 요청 전체를 처리 중 집합(`integration:menu-sync:processing`)으로 옮겨 연동마다 한 번 불러오고, 끝나면 처리 중 집합을 지운다 ([POS 메뉴 연결](#pos-메뉴-연결)). 서버가 중간에 죽어 처리 중 요청이 남으면 다음 회차가 되돌려 다시 부른다. 요청 회차는 서버가 여러 대여도 한 대만 돈다 (ShedLock `posMenuSyncRequested`, 정기 회차 `posMenuSync` 와 따로). 불러오는 동안 온 요청은 다음 회차에 또 불러온다. 불러오기 실패는 로그만 (매일 정기 불러오기가 채운다) |
   | `order.order.completed.v1` · `order.order.cancelled.v1` | `data.orderId` 의 주문을 토스 `GET /merchants/{merchantId}/order/orders/{orderId}` 로 읽어 판매로 저장한다 (매일 수집과 같은 저장이라 중복되지 않는다). 완료 · 취소가 아닌 주문은 저장하지 않는다. 판매 수집 완료일은 바꾸지 않는다 |
   | 그 밖 (매장 정보 · 다른 주문 단계 · 결제 등) | 건너뛴다 |
   - 앱 설치 · 삭제는 이벤트 본문이 아니라 토스의 지금 상태를 따른다 (#425 리뷰): 웹훅은 순서가 보장되지 않아서, 삭제 뒤에 늦게 온 설치가 앱을 지운 가맹점을 다시 연결하거나, 다시 설치한 뒤에 늦게 온 삭제가 새 연결을 끊지 않게 한다. 토스 장애면 503 으로 답해 다시 받는다.
   - 같은 가맹점의 설치 · 삭제는 토스 확인부터 연동 변경까지 가맹점 잠금(Redis `integration:tossplace:merchant-lock:{merchantId}`, 2분, 토큰으로 풀기) 안에서 한 번에 하나만 한다. 이미 잡혀 있으면 기다리지 않고 503 으로 답해 다시 받는다. 토스를 기다리는 동안 DB 트랜잭션을 붙잡지 않으려고 DB 잠금 대신 쓴다.
   - 로그에는 종류 · 이벤트 ID · 전달 ID · `merchantId` · 칸 이름 구조(값 없음) · 처리 결과만 남긴다. 본문 값은 저장 · 로그하지 않는다 (매장 · 주문 이벤트에 사업자번호 · 전화번호가 있을 수 있다).

## 토스 판매 수집

`PosSalesSyncJob`은 매일 03:00(한국 시간) 해제하지 않은 토스 POS 연동을 수집한다 (#352). `tossPlaceRestClient`로 주문 목록 커서 API를 호출해 완료·취소 주문을 모든 페이지에서 읽는다. 조회 상태는 `orderStates` = `COMPLETED` · `CANCELLED`로 지정한다. 조회 범위는 결제 내역 변동 시각 기준 `from` = 연동의 판매 수집 완료일 다음 날에서 7일 앞의 0시, `to` = 오늘 0시(한국 시간)다. 완료일이 없으면 `from` 없이 처음부터 읽는다. 결제 취소는 결제 내역 변동 시각을 바꾸므로 범위에 들어온다. 결제는 두고 주문만 취소하면 이 시각이 바뀌는지 토스 문서에 없어서 최근 7일을 겹쳐 다시 읽는다. 다시 받은 주문은 판매 저장이 중복 없이 늘어난 취소 수량만 반영한다. 7일보다 늦은 주문 취소는 주문 취소 웹훅(#353)으로 받는다. 이미 어제까지 완료했으면 조회하지 않는다.

판매 입력으로 바꾸지 못한 주문은 그 주문만 건너뛰고 주문 번호를 로그에 남긴다. 다시 받아도 계속 실패하므로 완료일을 막지 않는다. 페이지마다 `SalesService.saveOrders`로 저장한다. 저장하지 못한 주문이 있으면 나머지 페이지는 끝까지 저장하되 완료일을 기록하지 않는다. 응답 전체 모양이 틀리거나 조회가 실패하면 그 자리에서 멈추고 완료일을 기록하지 않는다. 커서가 반복되거나 1,000페이지를 넘어도 실패로 처리한다. 다음 페이지를 읽기 전마다 연동 상태를 다시 확인해 수집 중 해제했으면 더 읽지 않는다.

주문 줄의 `item.title`과 `optionChoices[].option.title`·`title`을 `PosMenuClient`의 코드 함수로 변환한다. 그룹 이름이 없는 선택지는 연결 코드를 추측하지 않고 그 주문을 건너뛴다. `diningOption`의 `HERE`는 `DINE_IN`, `TOGO`·`PICKUP`은 `TAKEOUT`, `DELIVERY`는 `DELIVERY`다 (#358). 유형은 줄마다 `PosOrder.Line.orderType`으로도 보낸다. 주문 줄의 유형이 섞이면 주문 유형은 `UNKNOWN`이고, 재고 차감은 줄 유형을 쓴다. `CANCELLED`는 모든 줄의 수량을 취소 수량으로 보낸다. 주문 할인(`chargePrice.discountAmount`)과 줄 할인(`appliedDiscounts[].amount`)은 부호와 관계없이 절댓값을 할인액으로 받는다. 매출은 줄 금액만 더하므로 완료 주문은 주문 전체 할인을 줄 할인에 나눠 넣는다 (#449, `PosOrderClient.spreadOrderDiscount`). 나눌 금액은 줄 금액 합(줄 할인 뺀 값) − `chargePrice.totalAmount`이고, 줄 금액 비율로 원 단위로 버려 나눈 뒤 남은 원은 나머지가 큰 줄부터 1원씩 더한다. 그래서 줄 금액 합이 결제액과 같다. 차이가 0 이하이거나 처음 받은 주문이 취소 주문이면 나누지 않는다. 그전에 저장한 토스 주문은 `V202612051600` 마이그레이션이 같은 방식으로 한 번 맞췄다.

결제 기록(`sales_payment`)은 `PosPaymentSyncService`가 `SalesService`를 통해 채운다 (#449). 주문을 저장한 뒤(매일 수집 페이지마다 · 주문 웹훅) 결제 기록이 하나도 없는 주문, 주문은 취소됐는데 승인 결제가 남은 주문, 완료 주문은 `GET /merchants/{merchantId}/payment/payments/by-order-id`로 결제를 다시 묻는다. 토스에는 주문 단위 결제 조회만 있다. 결제 승인·취소 웹훅(`payment.payment.approved.v1` · `payment.payment.cancelled.v1`)은 본문 결제를 바로 반영하고, 주문을 아직 받지 않았으면 건너뛴다(주문 완료 때 묻는다). 같은 결제(주문 + 결제 ID)는 한 행이고 다시 받으면 상태·금액·시각을 새 값으로 바꾼다. 결제 수단은 `CARD` → `CARD`, `CASH` → `CASH`, `BARCODE`(간편결제) → `EASY_PAY`, 나머지 → `OTHER`다. 카드사는 `cardDetails.cardBrand`다. 토스 결제 시각에 시간대가 없으면 한국 시간으로 읽는다. 상태가 `APPROVED` · `CANCELLED`가 아니거나 값이 빠진 결제는 건너뛴다. 토스 Open API의 매장별 호출 제한(최대 100개, 초당 10개 충전)에 맞춰 결제 조회는 최소 100ms 간격으로 부르고, 연속 3회 실패하면 그 매장의 이번 수집에서 나머지 결제 조회를 멈춘다. 결제 조회 실패는 판매 저장과 수집 완료일을 막지 않는다. 완료 주문은 승인 합계가 `total_amount`와 같아도 같은 금액의 결제 수단 변경을 놓치지 않으려고 다시 묻는다. 한 번의 수집에서 같은 주문은 한 번만 묻는다. 매일 수집은 최근 7일 주문을 다시 읽지만, 그보다 오래된 주문의 누락 결제는 이 재수집으로 채워지지 않는다.

## 매출 집계

매출 탭의 매출 보기(UF-17 1 ~ 4단계) · 홈 "오늘 매출"(UF-05) · 메뉴별 판매(구현-4-4)가 같이 쓰는 기준이다 ([#52](https://github.com/SongJunPyo/NanSoGong/issues/52)). API는 `GET /api/stores/{storeId}/sales/summary`(기간 합계 · 추이 · 비교) · `…/sales/calendar`(한 달) · `…/sales/days/{date}`(하루 상세)다. 입출금(금융 거래일 기준)과는 합산하지 않는다.

1. **매출액은 줄 기준 순매출**이다: Σ `sales_order_item.amount` × (`quantity` − `canceled_quantity`) ÷ `quantity`. 줄 금액은 할인을 뺀 결제액이고(부가세 포함, 공급가를 나누지 않는다), 취소된 수량만큼 비율로 뺀다. `refunded_amount` 는 쓰지 않는다 (판매 저장이 채우지 않는다, [판매 → 재고 차감](#판매--재고-차감) 19).
2. 반올림하지 않은 줄 값을 모두 더한 뒤 **합계를 원 단위로 반올림**한다(.5는 올림). 날짜별 · 주별 · 월별 값도 같은 방식이다.
3. 함께 주는 금액: 할인액 = Σ 줄 `discount_amount` × 남은 수량 비율, 취소액 = 줄 금액 합계 − 매출액 (반올림한 값끼리 빼서 매출액 + 취소액 = 줄 금액 합계).
4. 주문 단위 할인(쿠폰)은 줄의 `discount_amount` 에 나눠 들어와야 매출액이 결제액과 같다. POS 수집(구현-1-9)이 지킬 규칙이고, 판매 저장은 줄 합계와 주문 합계가 달라도 그대로 받는다.
5. 날짜는 **원래 주문의 영업일**(`business_date`)이다. 나중에 들어온 취소도 원래 영업일 매출에서 뺀다. 그래서 지난 숫자가 바뀔 수 있어, 응답에 받은 범위(`receivedFrom` · `syncedUntil`)를 함께 준다.
6. **주문 건수**는 남은 수량이 있는 줄이 하나라도 있는 주문이다. 모든 줄이 전부 취소된 주문은 빼고, 부분 취소 주문은 센다. 주문 `status` 는 보지 않는다.
7. 객단가 = 매출액 ÷ 주문 건수 (반올림 전 합계로 나눈 뒤 원 단위 반올림). 주문이 0건이면 `null` 이다 (0원으로 보여 주지 않는다).
8. 증감액 = 기준 − 비교. 증감률 = 증감액 ÷ 비교 × 100 (소수 첫째 자리). 비교 쪽이 0이거나 받은 자료가 없으면 증감률은 `null`("비교 불가")이다.
9. 시간대별은 주문 시각(`ordered_at`)의 한국 시간 0 ~ 23시로 묶는다. 주는 월요일에 시작한다.
10. **받지 못한 날은 0이 아니라 `null`** 이다. 받은 범위는 첫 판매 영업일 ~ POS(`TOSS_PLACE`) 연동의 마지막 동기화 날짜이고, 끝을 정하는 방식은 [입출금 조회](#입출금-조회) 4와 같다. 범위 안 판매 없는 날은 0, 판매가 들어온 날은 범위 밖이어도 보여 준다. 받은 날이 하나도 없으면 합계도 `null` 이다.
    - POS 수집(구현-1-9)이 아직 없어서 실제 연동의 `last_synced_at` 이 비어 있다. 그래서 판매가 들어오지 않은 날은 모두 받지 못한 날이 된다.
    - 받은 범위를 `sync_state` 의 `ORDER` 로 더 정확하게 정하는 방식은 POS 수집을 만들 때 정한다.
11. **메뉴별 매출은 POS 메뉴 코드 + 지금 연결**(`pos_menu_mapping` 기본 메뉴 행, 주문의 연동 기준)로 묶는다. 판매 줄의 `menu_id` 는 저장할 때 한 번만 정해져서 나중에 연결한 판매가 빠지므로 쓰지 않는다. 판매량 = Σ(`quantity` − `canceled_quantity`), 매출은 1과 같다. 미연결은 POS 이름으로 따로 묶어 "미연결"로 보여 주고, 제외(재고 안 씀) 메뉴도 매출에 넣는다. 연결을 바꾸면 지난 판매도 새 메뉴로 옮겨 보인다.
12. 하루 상세의 결제 수단은 저장된 결제의 승인·취소 기록을 별도로 보여 준다. 판매 줄에 결제 수단을 임의 배분하지 않고 부분 환불 금액을 추정하지 않는다. 결제 건수는 주문 건수와 다르며 수집 완료를 보증하지 않는다. 승인액·취소액은 순매출과 합산·대조해 같다고 단정하지 않는다. 결제 기록 미수신과 수신된 0원을 구분한다. 응답은 [하루 결제 수단 조회](backend.md#하루-결제-수단-조회)를 따른다.
13. `sales/summary.overview`는 판매 유형별 주문 건수·비율(`orderTypes`), 요일별 평균(`weekdayAverages`)·시간대별 평균(`hourAverages`), 수신 날짜 수(`receivedDays`)를 제공한다. 유형은 저장된 `order_type`의 DINE_IN·TAKEOUT·DELIVERY·UNKNOWN이며 남은 판매 줄이 있는 주문만 한 번 센다. 미수신 기간의 유형 목록은 비우고 실제 0건은 유형별 0을 준다. 비율은 주문 건수 기준 소수 첫째 자리다.
14. 평균 분모는 조회 기간에서 수신된 날짜 수다. 요일별은 해당 요일의 수신 날짜만 센다. 받은 판매 0일은 포함하고 미수신일은 제외한다. 평균 매출은 반올림 전 합계를 나눈 뒤 원 단위, 평균 주문 수는 소수 첫째 자리로 반올림한다. 분모가 0이면 평균은 null이다. 요약·유형·평균은 같은 REPEATABLE_READ 스냅샷으로 읽는다. 당일 값은 진행 중 누적이며 하루 전체와의 비교를 동일 시각 비교로 표시하지 않는다.
15. 공개 현황은 `SalesSummaryService.getOverview`, 내부 업무는 기존 `getSummary`를 사용한다. 내부 조회는 대시보드 전용 유형·평균·결제 집계에 의존하지 않는다. 화면별 비교 기간·표시는 [프론트 매출 조회](frontend.md#매출-조회)를 따른다. 원가율 · 비용 구성은 [원가율 · 비용 구성](#원가율--비용-구성), 예상 이익은 [예상 이익](#예상-이익)에 있다.
16. 기간 결제·환불은 판매 줄과 별도로 저장된 결제 기록을 집계한다. 총 결제금액은 현재 승인 상태의 합계, 환불금액은 결제 취소가 확인된 기록의 합계이며 취소 수량에서 추정한 판매 취소액·은행 환급 입금액과 다르다. 나중에 받은 결제 취소도 원 주문 영업일에 반영한다. 미수신·일부 수신·부분 환불 미확인은 합계를 null로 두며 전체 수집 완료를 보증하지 않는다. 응답·확인 기준은 [기간 결제·환불 합계](backend.md#기간-결제환불-합계)를 따른다.
17. 매출 현황과 하루 상세는 요청 시작 시 서버 현재 시각을 한 번 고정해 판매·비교·시간대·결제/환불에 함께 적용한다. 현황의 판매 유형·평균도 같은 기준이다. 주문 시각이 이 기준보다 늦으면 제외하고, 미래 승인·취소는 발생 전 결제/환불로 집계하지 않는다. 결제 검증의 주문 환불 상태도 취소 시각이 기준보다 늦으면 아직 반영하지 않으며, 취소 시각 미확인은 기존대로 미확인 상태를 유지한다. 시연용 미래 주문도 같은 기준을 적용한다. 과거 주문의 나중 취소는 실제 취소 시각이 지난 뒤 원 주문 영업일에 반영한다. 하루 상세도 현황과 같이 `REPEATABLE_READ`로 읽어 조회 도중 수집된 주문·결제는 다음 요청부터 함께 반영한다. 오늘이 포함된 화면은 1분마다 재조회하며 미수신을 임의로 0원으로 만들지 않는다.
18. 홈 전용 동일 시각 비교는 서버에서 한 번 정한 현재 Instant와 POS `syncedUntil` 중 이른 시각을 오늘 주문 마감으로 사용하고, 그 한국 시각에서 7일 전 같은 시·분·초를 전주 주문 마감으로 사용한다. 동기화 시각이 없거나 오늘보다 이전이면 비교를 생략하고 저장된 오늘 매출은 현재 조회 시각까지 보존한다. 두 날짜 모두 영업일 기준을 유지하고 주문 발생 마감 이후 판매를 제외한다. 전주 주문의 이후 취소도 현재 조회 시각까지 확인된 취소라면 원 영업일에 반영하며, 아직 발생 전 취소는 반영하지 않는다. 홈의 동시간 비교만 이 계약을 쓰며 일반 기간·하루 상세·AI 분석 비교는 기존 하루 전체 기준을 유지한다.


## 입출금 조회

매출 탭의 입출금 보기(UF-17 5 · 6단계)다. API는 `GET /api/stores/{storeId}/sales/cashflow`(기간 합계 · 날짜별) · `…/cashflow/transactions`(거래 내역)다.

1. 날짜 기준은 **금융 거래일**, `bank_transaction.txn_at` 의 한국 시간 날짜다. 매출(POS 판매일 기준)과 합산하지 않는다. 순입출금(입금 − 출금)은 예상 이익이 아니다.
2. 조회에 넣기로 한 계좌(`bank_account.is_included`)의 거래만 센다. 해지한 계좌(`CLOSED`)도 과거 거래는 넣는다.
3. 날짜만 받은 거래(`txn_time_precision = DATE`)는 `txn_at` 이 그날 00:00이다. 응답에 정밀도를 그대로 주고, 화면은 시각을 보여 주지 않는다.
4. **받지 못한 날은 0이 아니라 `null`** 이다. 받은 범위는 **시작일(`receivedFrom`) ~ 마지막 동기화 날짜(`syncedUntil`)** 다.
   - 시작일은 조회에 넣기로 한 계좌의 가장 이른 거래 날짜다. 그 전 날짜는 수집 시작 전이라 `null` 이다. 조회에 넣을 계좌가 없거나 거래가 하나도 없으면 받은 범위가 없다.
   - 끝은 금융(`OPEN_BANKING`) 연동의 마지막 동기화 시각(`last_synced_at`)으로 정한다. 해제하지 않은 연동이 있으면 그중 가장 이른 마지막 동기화 시각까지 받은 것으로 본다. 그중 하나라도 한 번도 받지 않았으면 받은 범위가 없다.
   - 모두 해제했으면 마지막으로 받은 시각까지만 받은 것으로 본다.
   - 금융 연동이 없으면 받은 범위가 없다. 응답의 연동 목록이 비어 있으면 화면은 "연동 안 됨"을 보여 준다.
   - 받은 범위 밖이라도 거래가 들어온 날은 그대로 보여 준다.
   - 받은 날이 하루도 없으면 기간 합계도 `null` 이다.
   - 수집 범위를 `sync_state` 로 더 정확하게 정하는 방식은 거래 수집(구현-1-8)을 만들 때 정한다.
5. 분류가 `NEEDS_CHECK` 인 거래는 그대로 내보내고 화면이 "확인 필요"로 보여 준다. 분류 수정 · 비용 연결은 [운영 비용 관리](#운영-비용-등록--확인)(UF-18)에서 한다.
6. 기간은 시작일 · 종료일을 모두 포함하고 최대 366일이다. 시작일이 종료일보다 늦거나 366일을 넘으면 400.
7. 거래 내역은 최근 거래부터 보여 준다 (`txn_at` · 번호 내림차순, 정렬은 서버가 정한다).

## 저장 계좌 조회 · 집계 설정

1. `SalesBankAccountService`가 내 매장에 저장된 계좌의 가린 정보와 집계 포함 여부를 제공한다. 새 은행 인증·계좌 등록·거래 수집을 수행하지 않는다. 실제 수집 여부를 확인하지 못한 기록은 `STORED_RECORDS`로 안내하며 잔액을 노출하지 않는다.
2. `is_included`만 변경한다. 해지한 계좌도 과거 기록의 포함 여부를 설정할 수 있다. 계좌·원본 거래·이미 등록한 비용은 삭제하거나 금액을 변경하지 않는다. 제외 계좌는 [입출금 조회](#입출금-조회)와 새 비용 연결 후보에서 빠지며 기존 연결 비용은 유지한다.
3. 설정 변경은 비용 변경과 같은 매장 advisory lock(`139`, `hashtext(store_id)`)으로 직렬화한다. 같은 포함 값을 반복 저장해도 결과가 같고 기존 상태가 같으면 수정 시각도 바꾸지 않는다. 별칭·기관·계좌 식별자·연결 상태·잔액은 수정하지 않는다.
4. 계좌 조회·저장 API와 오류는 [저장 계좌 API](backend.md#저장-계좌-조회--집계-설정)를 따른다.

## 운영 비용 등록 · 확인

1. 비용은 `ExpenseService`로 등록 · 수정 · 조회한다. 분류는 RENT · PAYROLL · FEE · UTILITY · OTHER다. 재료 구매 대금은 운영 비용에 넣지 않는다. 금액 · 적용 기간 · 배분 방식 · 최초 입력 출처와 반영 상태를 보존한다. 실제 출금일과 비용 적용일은 별개다.
2. EVEN 비용은 휴무일을 포함한 적용 기간에 균등 배분한다. 기간별 반영액은 `원본 금액 × 겹친 일수 ÷ 적용 전체 일수`다. 중간 반올림 없이 합계만 원 단위 반올림(.5 올림)한다. ON_DATE는 발생일 하루에 전액 반영한다. 은행 비용의 기본값은 한국 시간 출금일 하루 · ON_DATE이며 사용자 확인 후 적용 기간을 수정할 수 있다. 배분 · 원가율 · 예상 이익 집계는 비용 원본 조회와 분리한다.
3. 금융 거래와 비용은 1:1로 연결한다. 최초 source는 유지하고 `bank_transaction_id`로 근거 거래를 연결한다. 반복 연결과 생성 재시도는 새 비용을 만들지 않는다. 비용을 제외해도 원본 출금은 보존한다.
4. 중복 후보는 같은 매장 · 같은 분류 · 같은 금액(오차 0원)이다. 은행 출금일이 ON_DATE 비용일 앞뒤 3일, EVEN 적용 기간 안 또는 앞뒤 7일이면 후보로 센다. 둘 다 출금이 없는 수동 비용은 적용 기간 · 배분 방식까지 같을 때 후보로 센다. 거래처명 · 적요 · 메모는 확인 보조 정보이며 필수 일치 조건이 아니다.
5. 기존 APPLIED는 유지하고 새 DUPLICATE_CANDIDATE는 합계에서 제외한다. 사용자가 같은 비용으로 확인하면 기존 비용에 연결하고 후보는 EXCLUDED로 남긴다. 별개로 확인하면 각각 APPLIED다. 두 개의 서로 다른 출금을 한 비용에 병합하지 않는다. 원본 금액 · 출처를 자동 덮어쓰지 않는다. 중복 검사는 신규 생성, 금액 · 분류 · 적용 기간 · 배분 방식 변경, 반영 요청 시 수행한다. 메모만 수정하거나 출금 근거만 연결하거나 같은 분류를 확인할 때는 기존 반영 상태를 유지한다. 제외한 비용을 다시 반영할 때도 중복 후보가 있으면 재확인이 필요하며, 별개 비용 확정은 SEPARATE로만 처리한다.
6. 직원별 급여는 개별 비용으로 저장하고 조회에서 합산한다. 출금에 연결되지 않은 반영 중 수동 급여 합계만 분리할 수 있다. 2~100개의 출금 합이 원래 금액과 같아야 하며 분류 · 적용 기간 · 배분 방식은 유지한다. 원본 제외 · 개별 비용 반영 · 은행 연결은 한 번에 처리한다.
7. 확인은 매장 · 한국 기준월 · 5개 비용 분류별로 저장한다. UNCONFIRMED(미확인), CONFIRMED(입력 확인), NOT_APPLICABLE(해당 없음)으로 구분한다. 기록 없음과 다음 달은 미확인이다. 양수 APPLIED 비용이 있으면 해당 없음으로 확인할 수 없다. 0원 비용 행을 확인 상태 대신 만들지 않는다.
8. 비용 추가 · 수정 · 제외 · 연결 · 분류 변경 시 영향을 받는 원래/바뀐 월 · 분류의 확인을 같은 트랜잭션에서 해제한다. 사용자 확인은 모든 비용의 자동 수집 완료를 보장하는 표시가 아니다. 미확인 항목은 분석 응답에도 보존한다.
9. 비용 API · 오류 · 조회 응답은 [운영 비용 API](backend.md#운영-비용-등록--관리)를 따른다. `ExpenseService.getPeriod(memberId, storeId, from, to)`는 APPLIED 비용 원본과 조회에 걸친 월별 확인 · 미확인 목록을 `ExpensePeriodResponse`로 제공한다. 다른 도메인은 비용 repository를 직접 사용하지 않는다. 원가 장부 조회 · 원가 반영률 · 예상 이익 계산은 이 계약에 포함하지 않는다.

## 예상 매출

저장된 수요예측을 현재 판매가로 환산한다. 공개 응답은 [예상 매출 조회](backend.md#예상-매출-조회)를 따른다.

1. 매장 소유권 확인 후 메뉴는 `MenuService.getMenus`, 수요는 `AgentForecastService.dailyForecasts`, 실제 매출은 `SalesSummaryService.getSummary(DAY)`로 읽는다. 예측 생성·스케줄러를 호출하거나 다른 도메인 표를 직접 읽지 않는다.
2. 삭제되지 않고 `ON_SALE`인 기본 메뉴만 대상으로 한다. 품절·판매 중지·옵션은 제외한다. 예상 판매액 = 저장된 예측 수량 × 조회 시점 현재 판매가다. 할인·취소·옵션은 미반영이다. 현재 가격이 바뀌면 환산액도 바뀐다.
3. 한국 어제까지는 실제 매출, 오늘부터는 저장된 예측으로 나눈다. 오늘 실제 누적을 예측에 더하지 않는다. 과거 실제 매출은 현재 판매가로 재계산하지 않는다.
4. 예측이 없는 메뉴·날짜는 null이며 0으로 채우거나 월말까지 늘리지 않는다. 전체 메뉴가 확보돼야 그날 예상액을 준다. 확보된 부분의 금액은 별도로 준다. 실제 미수신이나 예측 누락이 있으면 기간 전체 합계도 null이다.
5. 날짜별 표시액은 원 단위 반올림한다. 기간 예상액은 반올림 전 값을 더한 뒤 한 번만 반올림한다. 날짜 표시액 합과 기간 합계가 다를 수 있다. 매출·가격·예측은 같은 `REPEATABLE_READ` 조회로 읽는다.
6. 날짜별 가장 오래된/최근 `dataAsOf`, 한국 날짜 기준 경과 일수, 모델 버전을 보존한다. 이전 날짜 자료와 같은 날의 혼합 시각을 알린다. 경과 일수만으로 예측을 폐기하지 않는다. 최신 생성의 실패·자료 부족 원인은 현 계약에서 구분할 수 없음을 알린다.
7. 메뉴별 상한을 합쳐 매장 매출의 신뢰구간으로 만들지 않는다. 현 조회 계약은 합산 불확실성 범위와 모델/기준값 구분을 제공하지 않는다. 학습 모델만의 예측이라고 단정하지 않는다.

## 원가율 · 비용 구성

매출 탭 비용 분석(UF-18 3단계, 구현-5-4, #140)이다. API는 `GET /api/stores/{storeId}/sales/costs?from=&to=`(`SalesCostService`)다. 기간 검사는 [입출금 조회](#입출금-조회) 6과 같다 (양 끝 포함, 최대 366일, 위반 시 400). 오류는 `{ code, message }` 다: 기간 · 형식 오류 `400 INVALID_REQUEST`, 남의 매장 `403 FORBIDDEN`. 예상 이익(구현-5-5)은 [예상 이익](#예상-이익)에 있다.

1. **원가율 = 재료 · 포장재 원가 ÷ 매출액** (%, 소수 첫째 자리). 매출액은 [매출 집계](#매출-집계) 1 · 2 기준이다. 운영 비용은 원가율에 넣지 않는다.
2. **재료 · 포장재 원가는 판매 기준 추정값**이다. 레시피의 포장 · 배달 전용 줄(컵 · 뚜껑 등)로 차감한 포장재도 들어간다 ([판매 → 재고 차감](#판매--재고-차감) 6). 응답 칸 이름은 `material` 그대로다. 기간의 판매 항목(원래 판매의 영업일, 나중에 들어온 취소 포함)마다 재고 장부 원가를 `InventoryCostService.saleCosts` 로 받아 더한다. 폐기 · 손실 · 실사 차이는 넣지 않고, 응답의 추정 가정에 적는다.
3. 판매 항목의 원가 상태: `DONE` 은 재고 결과를 따른다 (`CONFIRMED` 원가 확인 · `NO_UNIT_COST` · `CANCEL_PENDING`, 결과에 없으면 `NO_LEDGER`). `PENDING` 은 `NOT_DEDUCTED`, `NEEDS_FIX` 는 `NEEDS_FIX` 로 원가 미확인이다. `SKIPPED`(재고 안 쓰는 메뉴)와 전부 취소된 항목은 반영률 대상에서 뺀다.
4. **원가 반영률 = 원가가 확인된 남은 판매 수량 ÷ 대상 남은 판매 수량** (%). 대상이 없으면 `null` 이다. 미확인 판매는 사유별 항목 수로 함께 준다. 전부 확인됐는지는 반올림한 반영률이 아니라 수량으로 판단한다.
5. **판매 자료를 다 받지 못했거나(매출 집계 10) 원가 미확인 판매가 하나라도 있으면 재료 원가 · 원가율 · 총비용 · 비중은 `null`** 이다. 0원으로 채우지 않는다. 확인된 판매만의 재료 원가(`confirmedAmount`) · 반영률 · 사유는 늘 준다.
6. 운영 비용은 `ExpenseService.getPeriod` 의 `APPLIED` 비용을 [운영 비용 등록 · 확인](#운영-비용-등록--확인) 2 로 기간 배분한다. 분류 5개를 모두 주고(없으면 0), 조회에 걸친 달 중 미확인인 분류는 `confirmed = false` 와 미확인 목록으로 알린다. 미확인이 있어도 금액은 입력된 비용 기준으로 준다.
7. **총비용 = 재료 원가 + 운영 비용.** 비중은 재료 원가와 운영 비용 분류별 금액을 총비용으로 나눈 값이다 (반올림 전 값으로 계산, 소수 첫째 자리). 총비용이 `null` 이거나 0 이면 비중은 `null` 이다.
8. 금액은 반올림 전 값을 모두 더한 뒤 합계만 원 단위로 반올림한다 (.5 올림). 매출 · 원가 · 비용 조회는 한 트랜잭션(`REPEATABLE_READ`)에서 읽는다.
9. 이 절에서 정하지 않은 것: 날짜 · 주 · 월별 추이 (지금은 기간 합계만). 날짜별 운영 비용만은 [재무 캘린더 비용](#재무-캘린더-비용)에 있다.

## 예상 이익

매출 탭 비용 분석의 예상 이익(UF-18 4 · 5단계, 구현-5-5, #174)이다. API는 `GET /api/stores/{storeId}/sales/profit?from=&to=`(`SalesProfitService`)다. 기간 검사 · 오류는 [원가율 · 비용 구성](#원가율--비용-구성)과 같다 (`SalesCostExceptionHandler` 를 함께 쓴다).

1. **예상 이익 = 매출액 − 재료 · 포장재 원가 − 운영 비용.** 추정값이며 순입출금([입출금 조회](#입출금-조회) 1)과 다르다. 음수(손실)도 그대로 준다.
2. 세 값은 `SalesCostService.getCosts` 결과를 그대로 쓴다 (같은 기준, 다시 계산하지 않는다). 그래서 `/sales/costs` 와 숫자가 같다. 원가율 · 총비용 · 재료 원가와 분류별 비중도 같은 결과로 함께 준다. 화면은 예상 이익과 비용 구성을 이 응답 하나로 보여 준다 (두 API 를 따로 부르면 요청 사이에 비용이 바뀌어 다른 시점 값이 섞일 수 있다).
3. 반올림: 원 단위로 반올림한 매출액 · 재료 원가 · 운영 비용끼리 뺀다. 화면에 보이는 숫자끼리 맞추기 위해서다 ([매출 집계](#매출-집계) 3 취소액과 같은 방식).
4. 판매 자료를 다 받지 못했거나 원가 미확인 판매가 있으면 (재료 원가 `null`) **예상 이익은 `null`(확인 불가)** 이다. 0원으로 채우지 않는다. 확인된 매출 · 확인된 원가(`confirmedAmount`) · 반영률 · 사유 · 운영 비용은 늘 준다.
5. 운영 비용에 미확인 달 · 분류가 있으면 금액은 입력된 비용 기준으로 주고, 상태와 미확인 목록으로 알린다.
6. 상태 `status`: `CONFIRMED`(모두 확인) · `EXPENSES_UNCONFIRMED`(입력된 비용 기준) · `UNAVAILABLE`(확인 불가, 예상 이익 `null`). 누락 항목 `missing`: `SALES_NOT_RECEIVED` · `MATERIAL_COST_UNCONFIRMED` · `EXPENSE_UNCONFIRMED` (없으면 빈 목록).
7. **이익률 = 예상 이익 ÷ 매출액 × 100** (%, 소수 첫째 자리). 분모는 [매출 집계](#매출-집계) 1 의 부가세 포함 매출액이다. 손실이면 음수 % 를 그대로 준다. 상태가 `CONFIRMED` 일 때만 주고, `EXPENSES_UNCONFIRMED`(빠진 비용 때문에 실제보다 높게 보일 수 있음) · `UNAVAILABLE` 이거나 매출이 0 이하면 `null` 이다.
8. 응답에 조회 기준 시각(`asOf`) · 받은 범위 · 적용 기준(`basis`) · 추정 가정(`assumptions`)을 함께 준다. 나중에 들어온 취소 · 비용 수정으로 지난 기간의 예상 이익이 바뀔 수 있다.
9. **계산에 반영된 비용 내역**(`expenses`)을 건별로 준다: `ExpenseService.getPeriod` 의 `APPLIED` 비용마다 원래 금액 · 적용 기간 · 배분 방식 · 출처 · 출금일 · 메모와 이 기간 반영액(`appliedAmount`, [운영 비용 등록 · 확인](#운영-비용-등록--확인) 2 배분식). 분류 · 적용 시작일 · 번호 순이다. 건별 반영액은 건마다 원 단위로 반올림해서, 더하면 분류 합계와 1원쯤 다를 수 있다 (분류 합계 · 예상 이익은 반올림 전 값을 더한 합계 기준). 원가율 · 비용 구성과 같은 스냅샷에서 읽는다 (한 트랜잭션, `REPEATABLE_READ`).
10. 결과를 저장하지 않고 조회할 때마다 계산한다. 비용을 수정하면 다음 조회에 바로 반영되고, 수정한 달 · 분류의 확인은 [운영 비용 등록 · 확인](#운영-비용-등록--확인) 8에 따라 풀린다.
11. 이 절에서 정하지 않은 것: 날짜 · 주 · 월별 추이.

## 재무 캘린더 비용

매출 탭 재무 캘린더의 날짜별 운영 비용(UF-17, 구현-5-2, #211)이다. API는 `GET /api/stores/{storeId}/sales/calendar/expenses?month=YYYY-MM`(`SalesDailyExpenseService`)다. 매출 캘린더(`…/sales/calendar`)와 따로 부른다. 오류는 매출 조회와 같은 `{ code, message }` 다 (`SalesExceptionHandler`: 월 형식 오류 `400 INVALID_REQUEST`, 남의 매장 `403 FORBIDDEN`).

1. 날짜는 **비용 적용일**이다. 실제 출금일([입출금 조회](#입출금-조회))과 다르고, 매출과 합산하지 않는다.
2. `ExpenseService.getPeriod` 의 `APPLIED` 비용을 [운영 비용 등록 · 확인](#운영-비용-등록--확인) 2 배분식(원가율 · 예상 이익과 같은 `SalesCostCalculator.share`)으로 **날짜마다** 나눈다. EVEN 은 적용 기간 하루 몫(`금액 ÷ 적용 전체 일수`), ON_DATE 는 발생일에 전액이다. 지난달부터 걸친 비용도 이 달 날짜 몫만 들어간다.
3. 그 달 1일부터 말일까지 모든 날짜를 준다. 비용이 없는 날은 0 이고 내역(`items`)이 빈 목록이다.
4. 반올림: 날짜 칸(`amount`)은 그날 몫의 합을, 건별 몫(`appliedAmount`)은 건마다 원 단위로 반올림한다. 월 합계(`total`)는 반올림 전 몫을 모두 더한 뒤 한 번만 반올림해서 [원가율 · 비용 구성](#원가율--비용-구성)의 같은 달 운영 비용과 같다. **날짜 칸을 더하면 월 합계와 몇 원 다를 수 있어** 화면이 안내한다.
5. 그 달에 미확인 분류가 있으면 `unconfirmed` 로 알린다. 미확인이면 0 원이 실제 0 원인지 알 수 없다 (화면은 0 원과 구분해 보여 준다).
6. 결과를 저장하지 않고 조회할 때마다 계산한다. 비용을 수정 · 제외 · 분류 변경하면 다음 조회에 바로 반영된다.

## AI 작업 · 제안 조회

화면이 AI 작업의 진행과 결과 제안을 보는 공통 API다 (#82). 레시피 초안 · 신메뉴 · 메뉴 개선 추천 · 쿠폰 · 발주 제안이 같이 쓴다. 작업을 시작하는 API는 각 도메인에 있고(레시피 초안: `POST /api/stores/{storeId}/menus/{menuId}/recipe-drafts`. 옵션 메뉴면 작업 입력에 `baseMenuName` 을 넣어 옵션 초안으로 시작한다, #220), 모두 `AgentJobStartService.start` 로 시작한다. 조회 주소는 `GET /api/stores/{storeId}/agent/jobs/{jobId}` · `…/agent/suggestions/{suggestionId}` · 목록 `…/agent/suggestions` 다.

1. 화면은 `ai_job` · `suggestion` 만 본다. Python 작업 등록부 · 체크포인트를 보지 않는다 ([DB 규칙](db.md#ai-작업-기록-ai_job)).
2. 남의 매장 주소는 403(`checkOwner`), 내 매장 주소에 다른 매장의 작업 · 제안 번호를 넣으면 없는 번호처럼 404다.
3. 작업 진행은 상태 · 현재 단계 · 오류 코드 · 결과 제안 번호 · 시각(접수 · 시작 · 끝 · 기한)을 준다. 요청 내용(`request_params`) · 오류 원문 · 추적 번호는 주지 않는다.
   - 진행 중인데 기한(`expires_at`)이 지났으면 `FAILED` · `TIMED_OUT`(끝 시각 = 기한)으로 보여 준다. 조회는 DB 를 바꾸지 않는다. DB 는 1분마다 도는 만료 정리 작업(규칙 9)이 닫으므로, 조회는 그 사이 틈(최대 1분)만 메운다.
   - 주문서 AI 작업(`PURCHASE_EXECUTE`)도 같다. 실행기 · AI 는 결제하지 않아 주문이 나갔을 수 있는 경우가 없다 (#408).
4. 제안은 내용(`payload`) · 근거(`evidence`) · 상태 · 버전 · 업무 키 · 바꾼 주체(`changeSource`) · 이유(`changeReason`)를 준다. 생성 맥락(`generation_context`) · 추적 번호는 서버 · AI 확인용이라 주지 않는다.
   - 저장 요청의 선택 칸 `status`(#151): `PENDING`(기본) · `NEEDS_FIX` 만 받는다 (그 밖은 400). `NEEDS_FIX` 는 쿠폰 제안 보류만이고 `evidence.stage` 가 `PRECHECK`(조건 없음 → `payload` 비어 있음) · `VALIDATION` 이어야 한다. 보내지 않으면 `PENDING` 이라 레시피 · 신메뉴 저장은 그대로다.
5. 화면은 작업이 `SUCCEEDED` 가 되면 `suggestionId` 로 제안을 불러온다. `FAILED` 면 `errorCode` 로 안내한다 (`TIMED_OUT`: 기한 안에 보고가 없음).
6. 작업 시작 요청은 새로 시작하면 202, 같은 업무가 진행 중이면 그 작업을 200 으로 준다. Python 에 넘기지 못하면 작업을 `FAILED` 로 닫는다. 다시 하면 될 수 있는 경우(5xx · 연결 실패 · 시간 초과 · 미설정)는 503, Python 이 거절한 경우(400 · 401 · 409, 우리 요청 · 설정 잘못이라 다시 눌러도 같다)는 500 이다. 모니터링에서 나눠 보려는 것이고, 화면 문구는 같다("잠시 후 다시 시도해 주세요"). 다시 누르면 새 작업이 생긴다.
7. Python 접수(`POST /jobs`) 응답 처리 (Python 쪽과 맞춘 기준):
   - 202 · 200 → 접수됨
   - 400 · 401 · 409 → 다시 보내도 같아서 바로 `FAILED`. `error_code` 는 응답의 `code` (`INVALID_JOB_INPUT` 등, JSON 이 아니면 `AI_HTTP_{상태}`)
   - 503 · 그 밖의 5xx · 연결 실패 · 시간 초과 → 같은 `jobId` 로 한 번 더 보낸다 (같은 내용 재전송은 Python 이 기존 작업을 돌려줘서 안전). 그래도 안 되면 `FAILED` (`AI_SERVICE_UNAVAILABLE` 또는 응답의 `code`)
   - 주소 · 토큰(`app.ai-service`)이 비어 있으면 부르지 않고 `FAILED`(`AI_SERVICE_NOT_CONFIGURED`) · 503 ("AI 서비스가 설정되지 않았어요"). prod 는 배포 스크립트(`infra/codedeploy/scripts/start.sh`)가 주소를, 비밀 `nansogong/prod` 가 토큰을 넣는다
8. 시간 초과 뒤 실패로 닫았는데 Python 이 실제로는 접수했을 수 있다. 그 작업은 워커의 첫 단계(맥락 조회)에서 끝난 작업이라 409 로 거절돼 LLM 을 부르기 전에 멈추고, 보고도 거절된다 ([DB 규칙](db.md#ai-작업-기록-ai_job)). 그래서 Python 에 취소를 따로 보내지 않는다. 닫기 전에 이미 보고가 왔으면(`last_report_seq > 0`) 닫지 않고 202 로 그 작업을 돌려준다. 작업을 시작할 때 같은 업무의 진행 중 작업이 기한을 넘겼으면(정리 작업이 아직 닫지 않았으면) `FAILED`(`TIMED_OUT`)로 닫고 새로 만든다.
9. **만료 정리 작업**(`AgentJobExpireJob`, 1분마다 · 매분 15초, #113): 진행 중(`PENDING` · `RUNNING` · `WAITING_AUTH`)이고 기한이 지난 작업을 `FAILED` · `TIMED_OUT` 으로 닫는다. 닫으면 진행 중 유일 인덱스가 풀려 같은 업무를 다시 시작할 수 있다.
   - 기한이 오래된 것부터 한 번에 100개, 남으면 같은 회차에 이어서 (최대 10번). 묶음마다 따로 커밋한다.
   - 조건부 갱신이다. 보고가 행을 잡고 있으면 기다리지 않고 건너뛰고(`SKIP LOCKED`), 보고가 기한을 늘렸으면 대상에서 빠진다. 정리가 먼저 닫으면 늦은 보고는 끝난 작업이라 거절된다.
   - 주문서 AI 작업(`PURCHASE_EXECUTE`)도 닫는다 (#408: 결제하지 않으므로 예외가 필요 없다. 주문서 결과는 실행기 보고가 기준).
   - 서버가 여러 대여도 한 대에서만 돈다 (`@SchedulerLock`).
10. **제안 목록**(`GET …/agent/suggestions`, #142): 홈 알림 · 제안 전체보기가 읽는다. 한 건 조회와 같은 모양(규칙 4)을 `Page` 로 준다.
    - 정렬은 고정이다: 긴급도(`URGENT` → `WARNING` → `NORMAL`) → 표시 순서(`priority` 작은 것부터) → 최근 순. 화면의 `sort` 는 쓰지 않는다.
    - `?type=` (여러 개 가능)으로 유형, `?status=` 로 상태를 거른다. 상태를 안 주면 대체된 옛 버전(`SUPERSEDED`)만 빼고 모두 준다 (승인된 지난 기록도 나온다). 홈 알림처럼 결정 전 것만 보려면 `?status=PENDING&status=NEEDS_FIX` 로 부른다.
    - 한 번에 최대 100개다. 더 큰 `size` 는 100 으로 줄인다.
    - 메뉴 개선 추천(업무 키 `menu-improve:menu:{menuId}`)은 상태와 관계없이 넣지 않는다 ([메뉴 개선 추천](#메뉴-개선-추천) 7).
    - 남의 매장 주소는 403, 다른 매장 제안은 나오지 않는다.

## 카페 트렌드 키워드

신메뉴 추천 화면의 키워드 버튼(#442)이 읽는 요즘 이슈 카페 키워드다 (#441). Python `POST /trend-keywords` 가 만든다. 모양 · 오류 코드는 [계약](../../contracts/trend-keywords/README.md), Python 쪽 규칙은 [AI 규칙 트렌드 키워드](ai.md#트렌드-키워드)에 있다. 작업(`ai_job`) · 제안이 아니다.

1. **전국 공통 결과 하나**를 Redis 키 `trend-keywords` 에 Python 응답 JSON 그대로 **30일** 보관하고 모든 매장이 같이 쓴다. 매장마다 부르지 않는다.
2. 정기 작업 `AgentTrendKeywordJob`: 매일 05:30 KST, **보관된 결과가 없거나 그 `baseDate` 가 오늘보다 14일 이상 지났을 때만** Python 을 부른다 (`baseDate` = 한국 오늘). 2주에 한 번 새로 만들고, 새 결과를 받기 전까지 이전 결과가 남아 화면이 비지 않는다. 응답이 몇 분 걸릴 수 있어 전용 스레드에서 돌고, 서버가 여러 대여도 한 대만 부른다 (ShedLock). 응답 대기는 `app.ai-service.trend-read-timeout`(10분) 전용 RestClient(`aiTrendRestClient`)다.
3. 200 이고 기준일 · 키워드 1개 이상이 있으면 보관한다. 502 · 503 · 그 밖 오류 · 연결 실패 · 시간 초과 · 읽을 수 없는 응답이면 저장하지 않고, **다시 부르지 않는다** (부를 때마다 요금). 다음 날 정기 작업이 다시 부른다. AI 서비스 주소 · 토큰이 없으면 부르지 않는다.
4. `app.trend-keyword.auto-job-enabled` 로 켜고 끈다: 로컬(`application.yml`) `false`, dev 서버(`application-dev.yml`) · 운영(`application-prod.yml`) `true`. 로컬 Redis 는 팀원마다 따로라 켜 두면 PC 마다 Claude 를 불러 각자 요금이 나간다.
5. 조회 `GET /api/stores/{storeId}/agent/trend-keywords` (`AgentTrendKeywordController`): 보관된 결과만 읽고 Python 을 부르지 않는다. 응답 `{ baseDate, keywords: [ { keyword, reason, sources: [ { title, url, date } ] } ] }` (`model` 은 주지 않는다). 새 Python 결과의 근거 글 `date` 는 Python 이 읽어 고친 `YYYY-MM-DD` 날짜다 ([계약](../../contracts/trend-keywords/README.md)). Spring 은 날짜 형식을 검사하지 않으며, 이전에 보관한 다른 형식이나 `null` 도 그대로 보여 준다. 보관된 결과가 없으면 200 `{ baseDate: null, keywords: [] }` (화면은 버튼을 숨긴다). 남의 매장은 `403 FORBIDDEN` (`{ code, message }`).

## 운영 분석

- 서버 집계와 예측 결과를 쓴다. 기준 시각 · 비교 기간 · 출처 · 누락 · 추정 가정을 함께 보여 준다.
- 분석 설명만으로 판매가 · 비용 · 운영 조건을 바꾸지 않는다.
- 관측된 변화를 확정된 인과 효과로 단정하지 않는다. 실제 결과와 사용자 수정 이력은 다음 제안의 참고 자료일 뿐, 효과가 입증됐다는 뜻이 아니다.
- 승인되지 않은 쿠폰 · 메뉴로 예상한 수요는 시나리오로 따로 표시한다. 확정 수요나 구매 허가로 쓰지 않는다.
- 부족한 재료를 더 소모하는 쿠폰은 조정하거나 보류한다.

### 매출 AI 원인 분석 · 운영 제안 (#247)

매출 분석 화면(#215)의 "AI 원인 분석" · "매출에 따른 운영 제안"이다. 칸 · 흐름은 [계약](../../contracts/sales-analysis/README.md)에 있다.

1. 작업은 기존 `OPERATIONS_ANALYSIS` 하나에 `request_params.scope` 로 업무를 나눈다 (매출 `SALES`, 홈 `HOME` — [홈 AI 운영 분석](#홈-ai-운영-분석-165)). 단계 생략 COMBINED는 원인과 운영 제안을 함께 만든다. 금융 진단은 DIAGNOSIS(원인 최대 세 개)와 ACTIONS(선택한 주제의 제안)를 별도 작업으로 만든다. 단계·주제·기준 진단 검증은 [계약](../../contracts/sales-analysis/README.md#흐름)을 따른다.
2. 시작은 통합 `POST /api/stores/{storeId}/agent/sales-analysis`, 단계별 `/sales-analysis/staged`다 (`AgentAnalysisController`). 새로 시작하면 202, 같은 매장·작업 종류·업무 키가 진행 중이면 그 작업을 200으로 반환한다. 통합은 분석·비교 기간, DIAGNOSIS는 단계와 분석·비교 기간, ACTIONS는 기준 진단과 정규화한 선택 주제가 같아야 중복이다. 기간 규칙은 매출 보기와 같다 (양 끝 포함 최대 366일, 비교 기간은 둘 다 넣거나 둘 다 뺀다). 여기에 더해 분석 기간 · 비교 기간은 **어제(한국 날짜)까지만** 된다: 오늘은 판매가 아직 다 들어오지 않아 매출이 줄어든 것처럼 보이기 때문이다. 시작 · 조회 모두 오늘이 들면 400 이다 (작업 입력을 다시 읽을 때는 보지 않는다). 화면은 기본 기간을 어제까지로 두고, 오늘이 든 기간을 고르면 어제까지로 잘라 보낸다. 오류는 `{ code, message }`: 기간 · 형식 `400 INVALID_REQUEST`, 남의 매장 `403 FORBIDDEN`.
3. 통합 분석의 업무 키 `sales-analysis:{from}-{to}:{compareFrom}-{compareTo}` (`yyyyMMdd`, 비교 기간이 없으면 `:none`). 비교 기간이 다르면 다른 업무다.
- DIAGNOSIS 키는 통합 기간 키에 `:d`를 붙인다. ACTIONS는 같은 사장님·매장·기간의 완료된 DIAGNOSIS 작업 번호와 정규화된 주제(PURCHASE·COUPON·MENU)로 `sales-actions:{진단 번호}:{주제 약자}`를 만든다. 결과는 DIAGNOSIS의 actions와 ACTIONS의 causes를 비우며, 선택하지 않은 유형은 REVIEW 보완 안내 외에 저장하지 않는다.
4. 분석은 **새 제안을 만들지 않는다.** 운영 제안은 이 매장의 기존 제안을 `suggestionId` 로만 가리키고, 새 발주 · 쿠폰이 필요하면 `suggestionId: null` 로 이동 안내만 한다. 근무 · 가격 · 발주 · 쿠폰을 자동으로 바꾸지 않는다.
5. 결과 저장 때는 가리키는 제안이 이 매장 · 같은 유형인지만 본다. 상태는 보지 않는다 (분석 도중 승인될 수 있다). 조회 `GET …/agent/sales-analysis?from=&to=&compareFrom=&compareTo=` 가 그 제안의 지금 상태를 함께 준다.
6. COMBINED 서버 계약은 재요청으로 새 작업을 만들더라도 이전 결과를 보관한다. 저장된 DIAGNOSIS의 재분석은 금융 현황과 `/sales/costs` 화면 모두 제공하지 않으며 자료 변경 안내와 기존 진단을 표시한다. 공통 조회는 같은 업무 키의 가장 최근 완료 결과와 진행 중 작업을 함께 반환하고, 작업이 진행·실패해도 기존 완료 결과를 유지한다.
7. 맥락 내부 API `GET /internal/ai-jobs/{jobId}/sales-analysis-context`: 운영 분석 · `scope: SALES` · 진행 중 · 요청자가 있는 작업만 (아니면 409, 없으면 404). 작업 행의 매장 · 요청자 · 기간으로 매출 쪽 `SalesAnalysisContextService.context`([도메인 사이 메서드 계약](#도메인-사이-메서드-계약))를 부른 값(`sales`)에 이 매장의 검토 대기 제안(발주 · 쿠폰 · 메뉴, 사장님 제안 목록 순서(긴급도 → 표시 순서 → 최근)로 20개까지, `pendingSuggestions`)을 붙인다.
8. 조회의 `stale`: 매출 쪽 `dataAsOf`(지금 자료 기준 시각)가 `result.dataAsOf` 보다 늦으면 `true`. `dataAsOf` 가 `null`(자료가 하나도 없음)이거나 결과가 없으면 `false`. 결과 저장 때 `dataAsOf` 를 지금 값과 대조하지 않는다: 분석 도중 판매가 들어오면 저장이 거절되기 때문이다. 그런 결과는 저장된 뒤 `stale` 로 보인다.
9. 운영 분석 업무 오류는 `AgentAnalysisException`(`{ code, message }`): `400 INVALID_REQUEST` · `404 AGENT_JOB_NOT_FOUND` · `409 AGENT_JOB_CONFLICT`. Python 그래프의 흐름 · 출력 검사는 [AI 규칙 매출 AI 분석](ai.md#매출-ai-분석)에 있다.
10. 회원별 분류 끄기 (#304): 분석은 매장 단위로 모든 분류를 한 번에 만들고, 회원 설정은 조회 때 거르는 데에만 쓴다 (AI 호출 수와 무관). 설정은 회원 × 매장마다 한 행(`agent_analysis_setting`, [매장 분리](db.md#매장-분리))이며 `GET` · `PUT …/agent/sales-analysis/settings` 로 꺼 둘 분류 전체(`disabledCategories`, 값은 [계약 분석 분류](../../contracts/sales-analysis/README.md#분석-분류-category))를 읽고 바꾼다. 설정이 없으면 모두 켠다. 같은 값은 하나로 합쳐 분류 정의 순서로 저장한다. 모르는 분류 · `null` 원소 · 배열 없음은 `400 INVALID_REQUEST`, 남의 매장은 `403 FORBIDDEN`. 결과 조회는 꺼 둔 분류의 `causes` · `actions` 를 빼고 응답의 `disabledCategories` 에 그 분류를 준다. `category` 가 없는(#304 전에 저장된) 항목은 끌 수 없어 항상 남긴다. `missing` 은 거르지 않는다. 저장된 결과(`ai_job.result`)는 바꾸지 않는다. `mode`는 `BALANCED`(골고루, 기본값) · `SALES_FOCUSED`(매출 위주)다. 매출 위주는 조회에서 `SALES_TREND` 원인·제안을 먼저 표시하며 다른 분류를 추가로 제외하거나 AI 입력을 바꾸지 않는다. 저장 요청에서 mode를 생략하면 기존 모드를 유지한다.
11. 주간 자동 분석 (#304)은 한국 시간 월요일 09:00부터 직전 월~일을 분석하고 그 전 주를 비교한다. 5분마다 실행 가능 여부를 확인하며, 해제하지 않은 POS가 모두 CONNECTED이고 `IntegrationService.salesCompleteThrough`가 기준 일요일 이상인 매장만 시작한다. 수집 대기는 실행 횟수를 소비하지 않고 다음 회차에 확인한다. 기준 주 주문이 없으면 AI를 부르지 않는다. 비교 주 자료 부족만으로 건너뛰지 않는다.
12. 주간 작업은 COMBINED의 기존 기간 키를 쓰고 수동 분석의 동일 기간 성공·진행 결과를 공유한다. 실행 스레드의 ShedLock과 작업 키의 트랜잭션 advisory lock으로 중복 생성을 막는다. 같은 키의 성공이 있으면 자동 재생성하지 않으며 실패는 30분 이후 재시도한다. 같은 키의 작업이 총 3개면 자동 시작하지 않는다(수동 시작도 횟수에 포함). 접수 실패·시간 초과도 횟수에 포함하며 서버 재시작으로 초기화하지 않는다.
13. `GET …/agent/sales-analysis/weekly`는 AI를 시작하지 않고 `targetPeriod`·`comparePeriod`·`scheduledFor`·`status`·`attempts`·`nextRetryAt`·최근 `job`·회원 필터를 적용한 `analysis`·`fallbackToPreviousResult`·`notification`을 준다. status는 SCHEDULED(월요일 09시 전)·WAITING_FOR_DATA(수집 대기)·PENDING(실행 대기)·RUNNING·SUCCESS·FAILED·INSUFFICIENT_DATA·NOT_CONNECTED다. 이번 주 성공이 없으면 이전 주의 가장 최근 월~일·직전 주 비교 COMBINED 성공을 표시하고 fallback을 true로 준다. 실제 표시 기간은 `analysis.result.period`이고 `stale`은 자료 변경 의미를 유지한다. 다른 매장은 403이다.
14. 주간 결과 알림은 `weekly-sales:{resultJobId}`로 버전을 구분하고 실제 표시 결과로 연결한다(`/sales/weekly-analysis?resultJobId=…`). 요약은 제외 분류를 거른 원인·제안에서만 고른다. 표시할 원인·제안이 없거나 다섯 분류를 모두 끄면 알림을 주지 않는다. 읽음·지움은 기존 헤더 알림과 같이 브라우저의 회원·매장별 저장소에 남기며 새 결과 번호는 읽지 않은 알림이다. 출처별로 조회를 끝낸 목록의 읽음·지움 기록만 정리한다. 주간 조회 실패는 기존 헤더 알림의 진행·오류·기록 정리를 막지 않으며 주간 알림만 표시하지 않는다.

### 홈 AI 운영 분석 (#165)

홈 "오늘의 운영 브리핑"(UF-05 2단계)의 AI 요약 · 처리할 일이다. 칸 · 흐름은 [계약](../../contracts/home-analysis/README.md)에 있다. 매출 분석과 같은 방식(`OPERATIONS_ANALYSIS` · `ai_job.result`)이고 다른 점만 적는다.

1. `scope: HOME`, 작업 입력 `{ scope, businessDate }`. 업무 키 `home-analysis:{yyyyMMdd}` (한국 날짜, 하루에 한 업무).
2. 시작 `POST /api/stores/{storeId}/agent/home-analysis` (`AgentHomeAnalysisController`): 기존 서버 계약이며 현재 홈·전체 제안 화면에서는 시작·진행 조회를 호출하지 않는다. `refresh=false`는 오늘 작업이 하나도 없을 때만 새로 시작한다. `?refresh=true`(다시 분석)는 진행 중이 아니면 새로 시작한다. 새로 시작하면 202, 아니면 200. 응답은 브리핑 `aiAnalysis` 와 같은 모양. 자동 시작의 "오늘 작업 없음" 확인과 작업 생성은 업무 키 잠금(`AgentJobStartService.startIfNone`) 안에서 한다 (동시에 들어와 첫 작업이 접수에 실패해도 작업은 하나). 자동 시작이 AI 접수에 실패해도 200 (`failedJob`). 오류는 `{ code, message }`: 다시 분석의 접수 실패 503 · 500 `REQUEST_FAILED`, 남의 매장 403 `FORBIDDEN`.
3. 맥락 내부 API `GET /internal/ai-jobs/{jobId}/home-analysis-context`: 운영 분석 · `scope: HOME` · 진행 중 · 요청자가 있는 작업만 (아니면 409, 없으면 404). 홈 쪽 `HomeAnalysisContextService.context`([도메인 사이 메서드 계약](#도메인-사이-메서드-계약)) 값(`home`)에 이 매장의 결정 대기(`PENDING` · `NEEDS_FIX`) 발주 · 쿠폰 · 메뉴 제안 20개(`pendingSuggestions`)를 붙인다. `home.dataAsOf` 는 홈 쪽 값과 이 매장 발주 · 쿠폰 · 메뉴 제안(상태 · 개수 제한 없이 전부, 결정 포함)의 마지막 생성 · 변경 시각 중 늦은 값으로 바꿔 준다 (#369). 둘 다 메뉴 개선 추천은 넣지 않는다 ([메뉴 개선 추천](#메뉴-개선-추천) 7). 제안 시각은 제안 목록보다 먼저 읽는다. 홈 공개 응답을 그대로 넘기지 않는다.
4. 결과 `POST /internal/ai-jobs/{jobId}/home-analysis-result`: 요약 1 ~ 3줄 · 처리할 일(`URGENT` · `NORMAL`) · 제안 충돌 · 부족한 자료. 할 일은 발주 · 쿠폰 · 메뉴만 같은 유형의 이 매장 제안을 가리킬 수 있다 (입고 확인 · 재고 기록 확인 · 자료 확인은 가리키지 않는다). 매출 분석 결과 주소(`analysis-result`)와 따로다.
5. **제안 충돌 검증**: Python 이 맥락을 보고 충돌(`STOCK_SHORTAGE` 부족 재료를 더 쓰는 제안 · `DUPLICATE` 겹치는 제안)을 표시하고, Spring 은 가리킨 제안이 이 매장의 발주 · 쿠폰 · 메뉴 제안인지만 본다. 충돌 표시는 승인을 막지 않는다. 쿠폰 승인 때의 재고 충돌 검사는 쿠폰 쪽(#227)이 맡는다.
6. 조회는 홈 브리핑 `aiAnalysis` (`AgentHomeAnalysisService.view`): 가장 최근 완료 결과(오늘 것이 아닐 수 있다), 오늘 진행 중 작업, 오늘 마지막 작업이 실패했고 그 뒤 결과가 없으면 실패 작업. 할 일은 `URGENT` 먼저 정렬하고, 가리킨 제안의 지금 상태(`suggestionStatus`)를 붙인다. 충돌에는 상대 제안의 지금 상태(`relatedSuggestionStatus`)도 붙인다 (#369).
7. 오래됨: 오늘 결과가 아니면 `DATE_PASSED`, 오늘 결과라도 지금 기준 시각(홈 쪽 `dataAsOf` 와 발주 · 쿠폰 · 메뉴 제안의 마지막 생성 · 변경 시각 중 늦은 값) > `result.dataAsOf` 면 `DATA_CHANGED`. 제안의 결정(승인 · 보류 · 반려)도 켠다: 상태로 거르면 분석 뒤 생긴 제안이 결정돼 대기에서 빠질 때 기준 시각이 과거로 돌아간다. 화면은 "다시 분석"을 권하고 서버는 자동으로 다시 시작하지 않는다.
8. AI 가 연결되지 않았거나 실패해도 홈 조회는 정상이다: `aiAnalysis` 는 `available: true` 에 결과 없음 · `failedJob` 으로 보이고, 조회 자체가 실패하면 그 칸만 `HOME_AI_ANALYSIS_UNAVAILABLE`. `dataSummary` 는 서버 사실 요약(`SERVER_DATA`) 그대로이고 AI 결과와 섞지 않는다. Python 그래프의 흐름 · 출력 검사는 [AI 규칙 홈 AI 운영 분석](ai.md#홈-ai-운영-분석)에 있다.

## 사업자 진위확인

- 가입 화면의 사업자 확인은 사업자번호·대표자명·개업일자 일치와 계속사업자 상태를 함께 확인한다. 불일치·휴업·폐업·조회 실패를 등록 가능으로 처리하지 않는다.
- 최종 가입 시 서버에서 사업자 목록 전체를 재확인하고 회원 1개와 사업자별 매장을 한 트랜잭션으로 저장한다. 중복 아이디·사업자번호, 진위 불일치·휴업·폐업, 인증 증명 오류에는 가입을 거절한다. 사업자번호는 다른 계정에도 중복 등록할 수 없다.
- 회원 인증 도메인은 매장 저장·소유권 검사를 `StoreService`로 호출한다. 주기적인 사업자 상태 갱신은 별도 기능이다.
- API 계약은 [백엔드 규칙](backend.md#국세청-사업자-진위확인), 화면의 연결 범위는 [프론트 규칙](frontend.md#회원가입의-사업자-진위확인)을 따른다.

## 금융 수신 계약과 데모 분리

- 자금 탭은 [계좌 잔액만 예시](frontend.md#금융과-혜택)이고 입출금 예정은 [매장 자금 계획](#매장-자금-계획)의 정산 예정·등록 비용으로 계산한다. 실제 CODEF 인증·토큰 발급·계좌 등록·은행 수집기는 구현하지 않는다. 계좌 상태 `CONNECTED`나 수신 시각만으로 실제 은행 수집 성공을 표시하지 않는다.
- 출처 표시는 [금융 출처 메타데이터](db.md#금융-출처-메타데이터)를 사용한다. 시연 기간은 은행 수집 완료 범위를 확장하지 않으며 미래 시연 거래도 실제 거래로 표시하지 않는다. 실제·데모 출처가 섞이거나 확인되지 않으면 `STORED_UNVERIFIED`로 안내한다.
- 수집 구현 전 제공자는 은행 상품 코드·호출 환경·동의/인증·호출 한도, 불변 거래 식별자, 페이지 전체 완료와 정정/취소 규격을 확정한다. 실제 은행 자료는 데모 계좌에 저장하지 않는다. 계좌·원본 거래 저장은 연동 수집 책임이며 비용 분류·반영은 sales 서비스 책임이다.
- 원본 수신은 매장·계좌·제공자 거래 식별자 범위에서 중복을 막는다. 금액·날짜·상대 이름만으로 다른 거래를 합치거나 월세·급여로 확정하지 않는다. 정정/취소는 원본 연결을 보존하며 실제 제공자의 계약 전에는 임의 삭제·음수 변환하지 않는다.
- 수집 완료일은 모든 페이지와 저장 성공을 확인한 뒤 갱신하는 계약이 필요하다. 현재 입출금의 `syncedUntil` 규칙은 [입출금 조회](#입출금-조회)를 유지하며, 실제 수집기 도입 전 계좌별 완료일로 추정해 바꾸지 않는다. 부분 실패·미연동·인증 만료·해제·오류를 0건 성공으로 바꾸지 않는다.
- 인증 원문·실제 계좌번호·비밀번호·토큰은 응답·로그·AI 입력에 넣지 않는다. 실제 수집기 규격과 비밀값 보관·사용자 동의 검증은 별도 후속 계약 전까지 미구현이다.
## 매장 자금 계획

1. 현재 자금 안내는 [자금 계획 API](backend.md#매장-자금-계획-조회--계산)의 실제 저장 정산·운영 비용·매출·수요 예측과 사용자가 입력한 현재 잔액을 사용한다. 실시간 은행 잔액·개인별 대출 승인·실제 세액을 조회했다고 표시하지 않는다. 7·30일은 한국 오늘을 포함하며 같은 입력의 누적 기간이다.
2. 정산 예정은 이 매장의 승인 상태·미입금·대사 대기인 비현금 결제 중 예상 입금일·0 이상 예상액이 있는 기록만 집계한다. 이미 은행 거래에 연결된 결제·취소는 제외한다. 기록 없는 카드사·배달앱 입금을 만들지 않으며 예정 내역 없음과 0원 기록을 구분한다. 입금 예정일이 지난 미입금은 건수·금액·원래 날짜로 별도 안내하고 새 입금일 확인 전 잔액에 합산하지 않는다.
3. 비용 확인 상태는 `ExpenseService.getPeriod`로 읽는다. 결제일 확인 후보는 같은 sales 영역의 자금 계획 저장소에서 적용 기간과 무관하게 은행 미연결 APPLIED 비용을 읽어 이전 달 비용도 누락하지 않는다. 은행 거래에 연결된 비용은 다시 지출하지 않는다. `ON_DATE`·`EVEN` 모두 사용자가 확인한 결제일이 있을 때만 전액을 반영한다. `ON_DATE`의 적용일을 제안 날짜로 제공하되 사용자의 명시적 선택 없이 결제일로 간주하지 않는다. 다른 매장·이미 결제한 비용의 날짜 지정은 거절한다. 추가 원재료 등 예정 지출은 계산용 입력이며 원본 비용·은행 거래를 생성하지 않는다.
4. 기본 잔액은 입력 현재 잔액 + 등록 정산 예정 − 일자 지정 지출이다. 시작 잔액도 최저 잔액 후보다. 최초 운영 기준 미만일과 최저 날짜를 나누며 부족액은 max(0, 운영 기준 − 최저), 여유액은 max(0, 최저 − 운영 기준)이다. 잔액 미입력은 null이다.
5. 예상 매출은 저장된 메뉴별 예측을 현재 판매가로 환산한 서버 값을 사용한다. 사용자가 입금 반영 비율·지연 일수를 함께 선택한 경우만 내일 이후 예측을 예상 입금에 반영한다. 입금일은 달력 날짜에 입력한 일수를 더한 가정이며 은행 영업일·실제 지급주기를 확정한 값이 아니다. 오늘 또는 주문이 이미 저장된 날짜의 예측을 정산과 중복 반영하지 않는다. 조회 기간 안 입금 계산에 필요한 예측이 없으면 0으로 채우지 않고 예상 잔액·부족액·여유액을 null로 둔다. 등록 내역만의 별도 결과는 유지한다. 예측을 선택하지 않았거나 입금 비율이 0이거나 입금 지연으로 기간 안에 입금될 예측이 없으면 예측 서비스를 호출하지 않는다.
6. 예비 자금 목표는 이번 달 수신된 순매출 × 사용자가 정한 적립 비율이다. 당월 1일부터 한국 오늘까지 매출 자료가 없는 날이 있으면 예비 자금·보관 가능액을 null로 둔다. 실제 부가세 세액으로 표시하지 않는다. 잠깐 보관할 금액은 계산한 여유액에서 예비 자금 목표를 뺀 0 이상 금액이며 두 값 중 하나가 없거나 결제일 누락·비용 미확인이 있으면 null이다. 계산으로 실제 이체·가입·대출을 실행하지 않는다.
7. 정책자금·지역신용보증재단·은행 안내는 공식 사이트 탐색 링크다. 필요 금액을 개인 승인 한도·대출 신청 금액으로 확정하지 않는다. 예측·계산 입력은 해당 화면의 회원·세션·매장·한국 날짜 범위 메모리에서만 유지한다.

## 금융 안내 시연 기준

이전 `finance-guidance` 호환 API의 기준이다. 현재 자금 화면은 위의 매장 자금 계획을 사용하며 이 시나리오를 호출하지 않는다. 개인별 실제 추천·은행 인증·수집·신용 심사·대출 실행·가입은 제공하지 않는다.

1. 자금 입력은 독립 데모 시나리오다. `source = DEMO`는 메모리의 `SalesFinanceCalculator.Scenario.source`와 금융 안내 응답 `SalesFinanceGuidanceResponse.source`의 값이다. DB의 `source` 칸에 새 값을 추가하거나 새 표·칸을 만들지 않는다. 시작 잔액·날짜별 정산·지출·사용 용도를 명시하며 실제 계좌 잔액·POS 판매액·운영 비용과 합산하지 않는다. 저장 계좌의 포함 설정도 데모 시나리오 금액을 바꾸지 않는다.
   - 7일은 시작 잔액 320만원의 부족자금 예시, 30일은 시작 잔액 400만원의 여유자금 예시다. 서로 다른 시연 조건이며 같은 전망의 기간을 연장한 결과가 아니다. 화면과 응답 안내에도 이를 표시한다.
2. 기준일은 한국 오늘이다. **7일은 기준일+1일부터 +7일까지 7개 날짜**, **30일은 기준일+1일부터 +30일까지 30개 날짜**를 양 끝 포함해 조회한다.
   - 시작 잔액은 기준일 값이다. 결과에는 기준일의 시작 잔액도 별도 점으로 넣으므로 전체 잔액 점은 각각 8개·31개다. 기준일 점의 정산·지출은 0이며 미래 기간 합계에 거래로 더하지 않는다.
   - 미래 모든 날짜에 날짜순으로 한 행씩 정산·지출 값을 명시한다. 정산 또는 지출이 없는 날도 해당 값을 **0으로 명시**한다.
   - 행·날짜·금액이 빠지거나 null인 경우, 날짜가 중복·역순·기간 밖인 경우, 출처를 알 수 없는 경우는 계산 불가다. 없는 행을 거래 없는 날로 추정해 0으로 채우지 않는다.
3. 시연 운영 기준은 **100만원**이다. 실제 매장의 적정 운영자금으로 단정하지 않는다. 일별 예상 잔액은 `시작 잔액 + 누적 정산 − 누적 지출`, 최저 잔액은 **기준일 시작 잔액과 미래 기간의 모든 일별 잔액** 중 최솟값이다. 최저 잔액이 같은 날짜가 여러 개면 **기준일을 포함해 가장 이른 날짜**를 최저 잔액 날짜로 정한다. `부족액 = max(0, 운영 기준 − 최저 잔액)`, `여유액 = max(0, 최저 잔액 − 운영 기준)`으로 계산한다. 음수 잔액도 보존한다.
4. 부족액이 양수일 때만 부족 경고와 운영 기준보다 처음 낮아진 날짜인 **최초 부족일**을 표시한다. 시작 잔액부터 기준보다 낮으면 최초 부족일은 **기준일**이다. 상품 후보 근거의 **필요 시점은 최초 부족일**이며 최저 잔액 날짜와는 별개다. 부족액이 0이면 최초 부족일은 없고 운영 기준 유지 또는 여유자금 안내를 제공한다. 여유액은 같은 기간의 모든 예정 지출을 반영한 최저 잔액 기준이다.
   - 예: 시작 잔액 80만원, 7일 모두 정산·지출 0원 → 부족액 20만원, 최초 부족일과 최저 잔액 날짜는 모두 기준일이다.
5. 상품 후보의 근거는 데모 부족액·필요 시점·사용 용도다. 운전자금·인테리어·대환 용도를 구분하고 목적에 맞지 않는 상품은 제외한다.
   - 후보 선택 입력은 사용 용도(`purpose`)와 **시연용 필수 조건 선택**(`prerequisite`)이다. 필수 조건 선택은 `UNKNOWN`(미확인), `MET`(시연상 충족), `NOT_MET`(시연상 불충족)으로 구분한다. `NOT_MET`이면 선택 용도의 대출 후보를 제외한다. `UNKNOWN`은 미확인 조건을 남긴 조건부 후보를 허용하며 `MET`도 은행이 자격을 검증했다는 뜻이 아니다.
   - **부족액이 0이면 용도와 필수 조건 선택에 관계없이 대출 후보를 표시하지 않는다.** 예: 인테리어 용도여도 최저 잔액이 150만원이면 부족액 0원, 대출 후보 없음, 여유자금 안내다.
   - 계산 불가이거나 목록에 맞는 상품이 없어도 후보 없음으로 안내한다. 공개 최대 한도를 개인 승인 한도로 쓰지 않는다.
6. 신용등급·담보·소득·업력·기존 대출 등 미확인 조건은 은행 확인 필요로 표시한다. 후보 안내를 가입 가능·승인 완료·확정 금리로 표시하지 않는다. 부족액이 곧 대출 필요 금액이거나 대출이 유일한 해결책이라고 확정하지 않는다.
7. 후보 상품 설명·용도·확인 조건·공식 출처 URL·정보 확인일을 함께 관리한다. 공식 페이지를 검증한 뒤 목록을 수동 갱신하며 **실행 중 외부 상품 조회는 하지 않는다.** 목록에 없는 상품이나 확인되지 않은 상품 정보를 생성해 안내하지 않는다. 단기 운용은 유형 안내만 제공한다. 사업자 카드는 독립된 [공식 상품 안내](#사업자-카드-상품-안내)를 제공한다.
8. 수치 계산과 후보 선택은 sales 서버의 결정적 규칙이 담당한다. AI 설명을 추가할 때도 검증된 수치·후보·미확인 조건만 입력하며 상품·금리·조건·금액을 새로 만들거나 바꾸지 못한다. AI 연동 계약 상태는 [아키텍처 미정 사항](architecture.md#미정-사항)을 따른다.

## 사업자 카드 상품 안내

- 공식 자료로 검증한 카드 상품의 혜택·연회비·전월 실적·한도·주요 제외 조건·출처·확인일을 안내한다. 신용카드와 체크카드를 구분하고 상품별 공식 사이트·앱 신청 경로를 안내한다.
- 목록은 수동 관리한다. 실행 중 카드사 API 조회·자동 수집·실제 카드 사용 내역 조회는 하지 않는다. 확인되지 않은 상품이나 조건을 생성하지 않는다.
- 신청 버튼은 발급사 공식 상품 페이지로 이동한다. 난소공에서 신청서·인증값을 수집하거나 신청·심사·발급·결과 추적을 수행하지 않는다.
- 개인별 추천이나 발급 가능 판정으로 표시하지 않는다. 매장 실제 지출·예시 자금으로 절감액을 추정하거나 데모 대출 후보와 합산하지 않는다.

## 현재 범위 밖

요청이 없으면 만들지 않습니다. 화면이 필요하면 프론트 목업으로 대신합니다. 범위가 바뀌면 이 목록을 같은 PR에서 고칩니다.

| 기능 | 비고 |
|---|---|
| 실제 금융 계좌 연결·조회·잔액 · 서비스 내 금융 상품 가입·카드 신청·발급 · 대출 실행 | 저장 기록의 [계좌 조회·집계 설정](#저장-계좌-조회--집계-설정)·[입출금 조회](#입출금-조회)·[매장 자금 계획](#매장-자금-계획)은 제공한다. [사업자 카드 상품 안내](#사업자-카드-상품-안내)와 기관·발급사 공식 신청 경로 연결은 제공한다 |
| 운영 일정 (`schedule` 표) · 알림 설정 | 화면은 목업만. 주간 재고 정비 알림은 매주 월요일 09:00 고정 ([주간 재고 정비 알림](#주간-재고-정비-알림)) |
| 콤보 · 세트 메뉴 | 추천·운영 제안·쿠폰 구성에서 제외한다. 함께 구매하는 메뉴의 판촉은 기존 개별 메뉴의 쿠폰으로만 검토한다. 판매로 들어오면 `NEEDS_FIX` 로 둔다 |
| 메뉴 분석의 날씨별 판매 (구현-4-4) | 날짜별 날씨를 저장하지 않는다. 메뉴 분석은 기간 · 분류별 판매량 · 매출 · 증감만 본다 |
| 포괄 위임 주문 (한도 · 품목 · 주기 위임, 패스키 위임장) | 주문은 건별 승인만 |
| 자동 취소 · 반품 | — |
| 단골 가게 결과 미입력 알림 발송 | 화면의 "결과 미입력" 표시만 ([단골 가게 주문 대기 · 결과 입력](#단골-가게-주문-대기--결과-입력) 3) |
| 소비기한 관리 · 임박 알림 (입고분별 잔량, 재고 현황 임박 필터) | 입고 확정 때 `receipt_item.expiry_date` 는 저장만 한다 |
| 정정 요청 자동 전송 | 지원 범위 · 작업 코드 · 저장 계약이 정해진 뒤에 만든다. 지금은 직접 전달 안내만 |
| 실제 쇼핑몰(쿠팡 등) 로그인 · 주문 | 하지 않는다. 온라인 쇼핑몰 발주는 데모 쇼핑몰에서 한다 (#457, [아키텍처 미정 사항](architecture.md#미정-사항)) |
| 운영(prod) 배포 | 인프라는 dev 환경만 |
