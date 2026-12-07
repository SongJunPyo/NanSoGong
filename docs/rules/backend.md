# 백엔드 규칙

Spring Boot(`backend/`) 코드 규칙입니다. 구조의 기준은 수업 저장소 [WONIT-A/07_cicd](https://github.com/WONIT-A/07_cicd)의 `src/main/java/com/example/wonit/` 입니다. 클래스 모양이 애매하면 07_cicd의 같은 계층 파일(`AccountController`, `AccountService`, `Account`, `AccountResponse`, `AccountNotFoundException`, `BankTools` 등)을 참고합니다.

- 표 · 칸 · Flyway · 매장 분리는 [DB 규칙](db.md)을 봅니다.
- 도메인끼리 부르는 메서드는 [도메인 규칙](domain.md#도메인-사이-메서드-계약)을 봅니다.
- Python AI 서비스와의 경계는 [아키텍처](architecture.md#spring과-python의-경계)를 봅니다.

## 패키지 구조 (계층별)

```
backend/src/main/java/com/nansogong/
├── common/       설정 · 보안 · 공통 처리 (SecurityConfig, ExternalApiConfig, AppProperties, GlobalExceptionHandler …)
├── controller/   URL을 받아 service 호출
├── service/      업무 규칙 · 계산 · @Transactional
├── repository/   JPA Repository
├── model/        @Entity
├── dto/          요청 · 응답 record
├── exception/    BusinessException + 업무 예외
└── ai/           (비어 있음) AI 흐름은 Python 서비스에서 만든다
backend/src/main/resources/
└── db/migration/ Flyway SQL
```

- **기능별 패키지(`com.nansogong.inventory` 등)를 새로 만들지 않는다.** 도메인은 클래스 이름 접두사로 나눈다.
- 위 패키지 말고 새 패키지가 필요해 보이면, 07_cicd에 같은 역할의 패키지가 있는지 먼저 확인한다. 없으면 만들기 전에 사용자에게 묻는다.

## 계층별 규칙

| 계층 | 규칙 |
|---|---|
| Controller | 로직 없이 service 호출 · DTO 변환만 한다. 토큰 주인(회원 번호)은 `@AuthenticationPrincipal Jwt jwt` → `LoginMember.id(jwt)` (`common/`) 로 얻는다. 컨트롤러마다 변환 함수를 따로 만들지 않는다 |
| REST | URL은 명사, 동작은 HTTP 메서드로 표현한다. 생성 `201`, 삭제 `204`, 목록은 `Page<>` |
| DTO | `record` + `static from(Entity)`. **Entity를 그대로 응답하지 않는다** |
| 검증 | 요청 DTO에 `@NotNull` · `@Positive` 등을 달고 Controller에서 `@Valid` 를 붙인다 |
| Entity | `@Data` 금지, `@Getter` 를 쓴다. 값은 setter 대신 업무 메서드(`approve()`, `cancel()`)로 바꾼다 |
| 돈 · 수량 | `BigDecimal`. 비교는 `compareTo` 로 한다 (`equals` 금지). 자릿수는 [DB 규칙](db.md#이름--타입) |
| 예외 | `BusinessException(HttpStatus, code, message)` 을 상속한 업무 예외만 추가한다. **`GlobalExceptionHandler` 는 고치지 않는다** |
| 로그 | `@Slf4j`, `log.info("… {}", 값)`. 문자열 `+` 연결 금지. 개인정보 · 토큰을 로그에 남기지 않는다 |
| 매장 분리 | service 맨 앞에서 `StoreService.checkOwner(memberId, storeId)` 를 부른다 ([DB 규칙](db.md#매장-분리)) |
| 다른 도메인 | 다른 도메인의 repository · Entity를 직접 쓰지 않고 그 도메인의 **service 메서드**를 부른다 |
| 스케줄 | `@Scheduled` 에는 반드시 `@SchedulerLock` 을 붙인다 (서버가 여러 대여도 한 번만 실행). 시간대는 Asia/Seoul |
| 외부 API | `common/ExternalApiConfig` 의 `xxxRestClient` 를 쓴다. 새 클라이언트를 따로 만들지 않는다 |

예외 예시:

```java
public class InventoryItemNotFoundException extends BusinessException {
    public InventoryItemNotFoundException(Long id) {
        super(HttpStatus.NOT_FOUND, "INVENTORY_ITEM_NOT_FOUND", "품목을 찾을 수 없습니다: " + id);
    }
}
```

공용 `BusinessException` · `GlobalExceptionHandler` · `dto/ErrorResponse` 는 **구현되어 있다**. 다만 아직 `BusinessException` 만 받는다.

- **새 기능은 도메인별 오류 변환기를 만들지 않는다.** 업무 예외를 `BusinessException` 상속으로 만들면 `GlobalExceptionHandler` 가 `{ code, message }` 로 응답한다.
- **좁은 처리는 맨 앞, 넓은 처리는 16개를 지운 뒤.** Spring 은 `@ExceptionHandler` 를 advice 단위로 찾아 **맞는 메서드가 있는 첫 advice** 를 쓴다 (메서드 구체성은 advice 경계를 넘지 않는다).
  - `GlobalExceptionHandler` 는 `@Order(Ordered.HIGHEST_PRECEDENCE)` 로 맨 앞에 선다. `BusinessException` 은 `ResponseStatusException` 의 하위라, 맨 앞이 아니면 도메인별 변환기의 `ResponseStatusException` 핸들러가 먼저 잡아 예외가 들고 온 코드가 그 변환기 코드로 덮인다.
  - 맨 앞에 서도 기존 응답은 바뀌지 않는다. 맞는 메서드가 없는 예외는 다음 advice 로 넘어가기 때문이다.
  - 🚨 그래서 `GlobalExceptionHandler` 에 `ResponseStatusException` · 값 형식 오류 · `Exception` 같은 **넓은 처리를 더하지 않는다.** 맨 앞에서 넓게 받으면 아래 16개의 응답을 모두 가로채 도메인 코드(`EXPENSE_INVALID_REQUEST` 등)가 공용 코드로 바뀐다 (실제로 전체 테스트 37개가 깨졌다).
- 아래 도메인별 변환기 16개는 공용 처리가 생기기 전에 만든 것으로, **공용 처리로 옮기면서 하나씩 지운다** (담당자 브랜치가 머지된 뒤에 지운다): 인증 · 매장(`AuthExceptionHandler`), 날씨, 홈, 재고(`InventoryExceptionHandler`), 발주(`PurchaseExceptionHandler`), 메뉴 분석(`MenuAnalysisExceptionHandler`), 메뉴 · 레시피 · 신메뉴 · 메뉴 개선 추천(`MenuExceptionHandler`), 연동 목록 · POS 메뉴 연결(`IntegrationExceptionHandler`), 비용(`ExpenseExceptionHandler`), 원가율 · 비용 구성 · 예상 이익(`SalesCostExceptionHandler`) · 쿠폰 사용 현황 · 성과(`CouponPerformanceExceptionHandler`), 매출 조회 · 입출금 조회(`SalesExceptionHandler`).
- 16개를 모두 지운 뒤에 값 형식 · 필수 값 · `@Valid` · 저장소 일시 오류 · 그 밖의 오류를 `GlobalExceptionHandler` 로 옮긴다.

## Python 서비스용 내부 API

- Python(FastAPI · LangGraph)이 부르는 내부 API는 프론트용 공개 API(`/api/**`)와 나눈다. 서비스 인증과 매장 범위 검증을 적용한다.
- 내부 API도 계산 · 검증 · 저장은 도메인 service가 한다. Controller에 업무 로직을 넣지 않는다.
- 경로 · 인증 방식은 아직 정하지 않았다 ([아키텍처 미정 사항](architecture.md#미정-사항)). 계약이 정해지면 이 절에 적는다.
- 내부 계약의 JSON은 camelCase다. 금액 · 수량은 `BigDecimal`, 시간은 offset이 붙은 ISO 8601로 주고받는다.

## 외부 연동 · 설정

- 외부 API는 기본이 목업(`mock/`)이다. 응답 모양을 바꾸면 `mock/mappings/*.json` 도 같은 PR에서 고친다.
- `app.*` 설정을 추가하면 `application.yml` 과 `common/AppProperties.java` 를 함께 고친다. AWS 값이면 `application-aws.yml` 도 고친다.
- 새 환경변수를 추가할 때 함께 바꿀 곳은 [AGENTS.md 환경 규칙](../../AGENTS.md#4-환경--보안--github)을 본다.

### 매장 날씨 조회

- `GET /api/stores/{storeId}/weather`는 로그인한 회원의 매장 주소를 기준으로 시간별 예보를 반환한다. `WeatherService`가 캐시·외부 호출 전에 `StoreService.checkOwner`를 확인하고 `getMine`으로 저장된 주소를 읽는다. 주소·좌표·회원 번호는 요청 본문에서 받지 않는다.
- 카카오 주소 검색(`/v2/local/search/address.json`)의 `x`(경도)·`y`(위도)를 기상청 5km 격자로 변환하고, 기존 `kmaRestClient`로 `/getVilageFcst`를 호출한다. 매장 표·회원가입·프론트는 변경하지 않는다. 좌표는 DB에 추가하지 않는다.
- 응답은 `{ storeId, source: "KMA", mock, forecast }`다. `forecast`는 `{ kind: "FORECAST", issuedAt, forecastAt, fetchedAt, nx, ny, temperatureC, sky, precipitationType, precipitationProbability, precipitationAmount }`다. `issuedAt`·`forecastAt`은 한국 시간 오프셋이 있는 ISO 8601, `fetchedAt`은 수집 시각이다. `temperatureC`는 **관측 현재 기온이 아니라 `forecastAt`의 예보 기온**이다.
- `sky`는 `CLEAR`·`PARTLY_CLOUDY`·`CLOUDY`, `precipitationType`은 `NONE`·`RAIN`·`RAIN_AND_SNOW`·`SNOW`·`SHOWERS`다. 강수 확률은 0~100이다. `precipitationAmount`는 `강수없음`·`1mm 미만`·구간 값 등 공급자 표현을 유지하며 누락은 `null`이다. 누락·실패를 0도·맑음·강수 0으로 채우지 않는다.
- 02·05·08·11·14·17·20·23시 중 제공 지연 20분을 고려한 최신 발표분을 선택한다. 한국 시간 자정 전후의 날짜 전환을 처리한다. 명확한 `03`(자료 없음)이면 직전 발표분을 한 번 조회한다. 결과 코드를 확인하고 최대 10,000행까지 페이지를 모두 조회한다. 발표 시각·격자·중복 값이 모순되면 거절한다.
- 현재 시간대부터 가장 가까운 시간별 예보를 선택한다. 최대 3시간 뒤까지만 허용한다. 주소 검색 결과가 여러 개이면 첫 번째 위치를 임의로 사용하지 않는다. 서버별 주소 캐시는 24시간·최대 256개, 격자·발표분별 예보 캐시는 10분·최대 128개다. 주소가 바뀌면 새 주소로 조회하고, 캐시 사용 때도 매장 권한을 확인한다. 실패 결과는 저장하지 않는다.
- 실제 호출은 `KAKAO_BASE_URL`·`KAKAO_REST_API_KEY`·`KMA_BASE_URL`·`KMA_SERVICE_KEY`를 함께 설정한다. 기상청 키는 원본(Decoding)을 URI 변수로 한 번 인코딩한다. 기존 국세청 키는 유지한다. 목업 호출에는 실제 키를 전달하지 않는다. 한쪽만 목업이면 설정 오류로 거절한다. 설정 목록은 [Secrets 안내](../../infra/secrets/README.md#키-목록), 목업 데이터는 [목업 안내](../../mock/README.md)를 따른다.
- 오류는 `{ code, message }`다. 주소 미설정은 `409 STORE_ADDRESS_REQUIRED`, 미검색·다중 후보는 `422 STORE_ADDRESS_NOT_FOUND`·`STORE_ADDRESS_AMBIGUOUS`, 다른 매장은 `403 FORBIDDEN`이다. 설정 누락·외부 장애·자료 없음은 `503`, 모순·누락된 응답은 `502`다. 공급자 오류 원문·인증키·주소를 로그·응답·예외 cause에 넣지 않는다. 공용 `BusinessException` 구현 전에는 기존 인증 API처럼 `ResponseStatusException` 기반 `WeatherLookupException`과 날씨 전용 오류 변환을 사용한다.

- `GET /api/stores/{storeId}/weather/weekly`는 기존 단일 예보와 별도로 오늘 포함 7일을 반환한다. `{storeId,source,mock,from,to,status,fetchedAt,days,notices}`이며 `days`는 항상 날짜 순 7개다. 날짜 행은 `{date,status,source,regionName,forecast,message}`이고 미제공은 `UNAVAILABLE`·`forecast:null`이다. 전체 상태는 COMPLETE·PARTIAL·UNAVAILABLE이다.
- `WeatherWeeklyService`는 매장 권한·주소·기존 키 설정을 먼저 확인한다. 받은 단기예보에서 오늘은 현재 이후, 다음 날은 정오와 가까운 실제 시각을 하나 고른다. 남는 날짜는 기존 KMA 클라이언트와 키로 `MidFcstInfoService/getMidLandFcst`를 읽어 보완한다. 기존 단일 예보 API와 응답은 변경하지 않는다.
- 중기예보는 [기상청 중기육상 API](https://www.data.go.kr/data/15059468/openapi.do)의 주소별 광역 구역과 18시 발표분(제공 지연 30분)을 사용한다. `wfNPm`·`rnStNPm`의 오후 예보를 사용하고 `MID_FORECAST_PM`·광역 지역명을 명시한다. 기온은 제공받지 않아 null이다. 구역을 확정할 수 없는 주소·별도 도서 구역은 추정하지 않는다. 구역·발표분별 캐시는 30분·최대 128개이며 원가·매출·DB 칸을 변경하지 않는다.
- 강원 영동(`11D20000`)에는 태백시를 포함한다. `kind=MID_FORECAST_PM`의 `forecastAt`은 해당 날짜 오후 구간의 대표 시각인 `12:00+09:00`이며 정오의 시간별 예보를 뜻하지 않는다. 시간별 예보(`kind=FORECAST`)의 실제 예보 시각과 구분해 사용한다. 이 의미는 Swagger 응답 스키마에도 명시한다.
- 단기·중기 중 하나가 실패해도 확보한 날짜의 예보는 보존하고 notices에 안전한 안내를 넣는다. 키·주소·공급자 오류 원문을 응답하거나 로그에 남기지 않는다. 실제 이용에는 기존 `KMA_SERVICE_KEY`의 중기예보 조회서비스 활용 권한이 추가로 필요하다. 새 환경변수는 없으며 로컬 목업은 mock=true를 유지한다.

### 메뉴 검색 관심도 조회

- `POST /api/stores/{storeId}/menus/search-trends`는 로그인한 회원의 매장 권한을 확인한 뒤 지정한 메뉴 후보 검색어의 추이를 조회한다. 요청은 `{ startDate, endDate, timeUnit, keywordGroups: [{ groupName, keywords }] }`다. 날짜는 ISO 날짜, 단위는 `date`·`week`·`month`다. 2016년 이후부터 한국 시간 오늘까지 최대 366일(양끝 포함)을 허용한다. 묶음은 1~5개, 묶음당 검색어는 1~20개이며 이름·검색어는 각각 100자 이하의 비어 있지 않은 문자열이다. 앞뒤 공백·묶음 안 중복 검색어는 정리하고 같은 이름의 묶음은 거절한다.
- `MenuSearchTrendService`는 캐시·외부 호출 전에 `StoreService.checkOwner`를 확인한다. 외부 호출 중 DB 트랜잭션을 유지하지 않는다. 기존 메뉴·레시피·AI 제안을 변경하거나 DB에 저장하지 않는다. 다른 도메인이 사용하면 이 service를 호출하고 매장·요청자는 인증된 서버 컨텍스트에서 넘긴다.
- `MenuSearchTrendClient`는 기존 `naverDatalabRestClient`로 `/search`를 호출한다. NAVER API HUB의 `X-NCP-APIGW-API-KEY-ID`·`X-NCP-APIGW-API-KEY` 인증을 사용한다. 실제 주소는 `NAVER_DATALAB_BASE_URL=https://naverapihub.apigw.ntruss.com/search-trend/v1`, 키는 해당 Application의 `NAVER_CLIENT_ID`·`NAVER_CLIENT_SECRET`이다. 기존 Developers 인증과 혼용하지 않는다. 키 없는 기본 목업에는 항상 `mock-id`·`mock-secret`만 보낸다.
- 응답은 `{ storeId, source: "NAVER_DATALAB", mock, fetchedAt, startDate, endDate, timeUnit, results: [{ title, keywords, data: [{ period, ratio }] }] }`다. 원천의 주간 시작일(해당 주 월요일)·월간 시작일(해당 월 1일) 조정을 허용하고 조정된 날짜를 응답에 보존한다. 최대 5개 묶음의 같은 조회 기준을 유지하기 위해 시계열은 함께 반환한다. 묶음·검색어·날짜·중복·0~100 수치를 검증한다. 명시적인 `data: []`는 보존하되 누락 날짜를 0으로 채우지 않고, 묶음 누락·불완전 결과는 오류로 처리한다.
- 성공 결과만 요청 조건별로 서버 안에서 1시간·최대 128개 캐시한다. 캐시 응답에도 매장 권한을 확인하고 최초 수집 시각을 유지한다. 오류는 `{ code, message }`다. 입력은 `400 INVALID_REQUEST`, 다른 매장은 `403 FORBIDDEN`, 인증 미설정은 `503 NAVER_TREND_NOT_CONFIGURED`, 외부 장애·인증 실패·호출 제한은 `503 NAVER_TREND_UNAVAILABLE`, 불완전 응답은 `502 NAVER_TREND_INVALID_RESPONSE`다. 원천 본문·주소·키·예외 cause는 오류에 넣지 않는다.
- `ratio`는 해당 조회의 상대 검색 관심도이며 실제 검색 횟수·지역별 카페 방문 수가 아니다. 공식 계약은 [검색어 트렌드 조회](https://api.ncloud-docs.com/docs/naver-api-hub-search-trend)를 따른다. 목업 예시와 실제 데이터를 `mock`으로 구분한다.

### 홈 공휴일 조회

- `GET /api/stores/{storeId}/home/holidays?year=2026&month=12`는 전국 공통 공휴일을 반환한다. `year`(네 자리)·`month`(1~12)는 필수다. `HomeHolidayService`가 캐시·외부 호출 전에 `StoreService.checkOwner`를 확인한다. 매장 주소는 필요 없으며 공휴일을 매장의 휴무일로 단정하지 않는다.
- 응답은 `{ storeId, source: "KASI", mock, year, month, fetchedAt, holidays }`다. `holidays`는 `Page<{ date, name }>`이며 `date`는 한국 달력의 `YYYY-MM-DD`, `fetchedAt`은 원천 조회 시각이다. 기본 페이지 크기는 50, 정렬은 `date` 오름차순이다. `date`·`name` 정렬만 허용한다.
- `HomeHolidayClient`는 기존 `holidayRestClient`로 `/getRestDeInfo`를 호출한다. `solYear`·두 자리 `solMonth`·`pageNo`·`numOfRows=100`·`_type=json`을 전달한다. 단건 객체·복수 배열을 정규화하고 `isHoliday=Y`만 반환한다. 같은 날짜의 다른 공휴일명은 보존한다.
- 공급자 결과 코드·페이지·건수·날짜·중복 식별자를 검증하며 최대 10페이지·1,000행까지 읽는다. 전체 페이지가 성공한 뒤에만 반환한다. 명확한 성공 응답의 `totalCount=0`은 빈 페이지, 실패·불완전 응답은 오류다. 실패를 공휴일 0건으로 바꾸지 않는다.
- 서버별 캐시는 연월별로 공유하며 6시간·최대 24개월이다. 0건도 정상 응답이면 캐시하고 실패·부분 결과는 캐시하지 않는다. 캐시를 사용해도 매장 권한을 먼저 확인한다. DB 표·매장 설정·프론트는 변경하지 않는다.
- 실제 호출은 기존 `HOLIDAY_BASE_URL=https://apis.data.go.kr/B090041/openapi/service/SpcdeInfoService`와 `DATA_GO_KR_SERVICE_KEY` 원본(Decoding) 키를 사용한다. 키는 URI 변수로 한 번 인코딩한다. 이 키는 국세청과 공유하는 기존 설정이므로 임의로 교체하지 않는다. 키 없는 기본 목업에는 실제 키 대신 `mock-key`만 보낸다. 목업의 0건은 실제 달력 검증에 사용하지 않는다 ([목업 안내](../../mock/README.md)).
- 오류는 `{ code, message }`다. 입력 오류는 `400 INVALID_REQUEST`, 다른 회원의 매장은 `403 FORBIDDEN`, 인증 설정 누락은 `503 HOLIDAY_NOT_CONFIGURED`, 외부 HTTP·통신·결과 코드 실패는 `503 HOLIDAY_UNAVAILABLE`, 잘못된 원천 응답은 `502 HOLIDAY_INVALID_RESPONSE`다. 공용 예외 구현 전에는 공휴일 Controller 범위의 오류 처리만 사용하며 원천 본문·URL·키·예외 cause는 응답이나 로그에 넣지 않는다.

### 홈 주변 행사 조회

- `GET /api/stores/{storeId}/home/local-events?year=2026&month=12&radiusMeters=3000`은 저장된 매장 주소를 기준으로 월별 축제·행사를 조회한다. `year`(1000~9999)·`month`(1~12)는 필수이며 반경은 기본 3,000m, 허용 범위는 1~20,000m다. 초기 조회 범위로 둔 기본값이며 요청에서 조절할 수 있다.
- `HomeEventService`가 캐시·외부 호출 전에 `StoreService.checkOwner`를 확인하고 `getMine`의 주소를 사용한다. 기존 `kakaoRestClient`로 주소를 위경도로 변환하며 다중 후보 중 임의 위치를 선택하지 않는다. 매장 표·날씨 도메인·프론트는 변경하지 않고 좌표·행사를 DB에 저장하지 않는다.
- 기존 방식의 `tourRestClient`로 `/searchFestival2`에 `MobileOS=ETC`, `MobileApp=NanSoGong`, 월 첫날·말일(`eventStartDate`·`eventEndDate`), `_type=json`, `arrange=A`, `numOfRows=1000`, `pageNo`를 전달한다. 성공 코드는 실제 응답에서 확인한 `0000`이다. 단건 객체·복수 배열·명확한 0건을 정규화하고 전체 페이지(최대 10페이지·10,000행)를 읽은 뒤에만 반환·캐시한다. 제한 초과·중간 페이지 실패·중복 ID·모순된 건수를 정상 0건이나 일부 결과로 반환하지 않는다.
- 행사 기간이 조회 월과 겹치면 이전 달에 시작하거나 다음 달에 끝나도 포함한다. Haversine 직선 거리로 반경을 판정하고 응답 거리는 m 단위 정수로 반올림한다. 반경 판정은 반올림 전에 수행한다. 도보·도로 거리, 관객 수, 매출 증가율은 제공하지 않는다.
- 응답은 `{ storeId, source: "TOUR_API", mock, year, month, radiusMeters, fetchedAt, unlocatedEventCount, events }`다. `events`는 `Page<{ externalId, title, startDate, endDate, address, latitude, longitude, distanceMeters }>`다. 기본 50건·`startDate` 오름차순이며 `startDate`·`endDate`·`title`·`distanceMeters` 정렬만 허용한다. 동률은 시작일·외부 ID로 정렬해 페이지 순서를 고정한다. 페이지와 총건수는 전체 원천에 기간·거리 필터를 적용한 뒤 계산한다.
- 비어 있거나 0인 행사 좌표는 위치 미제공으로 분류해 거리 판정에서 제외한다. `unlocatedEventCount`는 **전국 조회 후보 중 조회 월과 겹치지만 좌표가 없어 주변 여부를 확인하지 못한 건수**다. 범위를 벗어나거나 숫자로 읽을 수 없는 좌표는 원천 오류다. 누락 좌표를 0,0이나 매장 좌표로 채우지 않는다.
- 서버별 전국 월별 원천 캐시는 6시간·최대 24개월, 주소 캐시는 24시간·최대 256개다. 실패·부분 결과는 캐시하지 않는다. 조회 권한과 최신 저장 주소는 매번 확인한다.
- 기본은 카카오·행사 모두 목업이다. 실제 호출은 `TOUR_BASE_URL=https://apis.data.go.kr/B551011/KorService2`, TourAPI 활용 승인을 받은 기존 `DATA_GO_KR_SERVICE_KEY` 원본(Decoding), `KAKAO_BASE_URL`·`KAKAO_REST_API_KEY`를 함께 사용한다. 원본 키는 URI 변수로 한 번 인코딩한다. 카카오와 행사 중 한쪽만 목업이면 `503 EVENT_CONFIGURATION_REQUIRED`로 거절한다. 목업에는 실제 키를 보내지 않는다. 환경변수 목록은 [Secrets 안내](../../infra/secrets/README.md#키-목록)를 따른다.
- 오류는 `{ code, message }`다. 입력 오류는 `400 INVALID_REQUEST`, 다른 매장은 `403 FORBIDDEN`, 주소 미설정은 `409 STORE_ADDRESS_REQUIRED`, 미검색·다중 후보는 `422 STORE_ADDRESS_NOT_FOUND`·`STORE_ADDRESS_AMBIGUOUS`, 인증 누락은 `503 EVENT_NOT_CONFIGURED`, 위치·행사 통신 실패는 `503 EVENT_LOCATION_UNAVAILABLE`·`EVENT_UNAVAILABLE`, 조회 한도 초과는 `503 EVENT_RESULT_LIMIT_EXCEEDED`, 잘못된 원천은 `502 EVENT_INVALID_LOCATION`·`EVENT_INVALID_RESPONSE`다. 기타 `ResponseStatusException`은 HTTP 상태를 유지하고 `REQUEST_FAILED`를 반환한다. 원천 URL·키·본문·주소·예외 cause를 오류나 로그에 포함하지 않는다.

### 국세청 사업자 상태조회

- API 계약은 `POST /api/auth/business-status`, 요청은 `{ "bizRegNo": "숫자 10자리" }`다. 가입 전 조회이므로 로그인 없이 호출한다. 인증키는 요청에서 받지 않는다.
- `AuthBusinessStatusService`가 기존 `ntsRestClient`와 `app.external.data-go-kr-service-key`를 사용해 국세청 `/status`를 호출한다. API 키·사업자번호·외부 오류 원문은 로그에 남기지 않는다.
- 응답은 `{ "bizRegNo": "숫자 10자리", "status": "ACTIVE" }`다. `status`는 `ACTIVE`(계속사업자), `SUSPENDED`(휴업), `CLOSED`(폐업), `NOT_FOUND`(명확한 미등록 응답)다.
- 잘못된 입력은 `400 INVALID_BUSINESS_NUMBER`, 외부 통신·HTTP 오류는 `503 NTS_UNAVAILABLE`, 누락·불일치·알 수 없는 응답은 `502 NTS_INVALID_RESPONSE`다. 오류 본문은 `{ "code": "...", "message": "사용자 안내" }`다.
- 공용 `BusinessException`·`GlobalExceptionHandler` 구현 전에는 기존 인증 코드와 같은 `ResponseStatusException`을 사용하고 이 Controller 안에서만 오류를 변환한다. 공용 처리가 생기면 그 계약으로 합친다.
- 이 API는 대표자명·개업일자 진위확인, 가입 허가, 매장 저장·상태 변경을 수행하지 않는다. 회원가입 화면은 아래 진위확인 API를 사용한다.
- 실제 주소·키는 기존 환경변수 `NTS_BASE_URL`, `DATA_GO_KR_SERVICE_KEY`로 전달한다. 실제 국세청과 목업을 어느 쪽으로 호출했는지 구분해서 검증한다. 기존 목업은 별도 미등록 시나리오가 없어 `0000000000`도 계속사업자로 응답한다.

### 국세청 사업자 진위확인

- `POST /api/auth/business-verifications`는 가입 전 단건 진위확인 API다. 요청은 `{ "bizRegNo": "숫자 10자리", "ownerName": "대표자명", "openingDate": "YYYYMMDD" }`다. 이름은 50자 이내이며 개업일자는 실제 달력 날짜인지 검증한다.
- `AuthBusinessVerificationService`가 기존 `ntsRestClient`·인증키로 `/validate`를 호출한다. 외부 요청은 `businesses: [{ b_no, start_dt, p_nm }]`이며 인증키·개인정보·외부 응답 원문을 로그에 남기지 않는다.
- 응답은 `{ "bizRegNo": "숫자 10자리", "status": "ACTIVE" }`다. `valid=01`이고 요청 정보가 일치하며 영업 상태가 `01`일 때만 `ACTIVE`다. 휴업은 `SUSPENDED`, 폐업은 `CLOSED`, 진위확인 불가는 `MISMATCH`다.
- 성공 응답의 `request_param`이 보낸 세 값과 일치하는지, 중첩 `status.b_no`가 같은 번호인지 확인한다. 누락·모순·알 수 없는 값은 `502 NTS_INVALID_RESPONSE`다. `valid=02` 응답은 중첩 영업 상태가 없어도 처리하며 상태조회로 대체해 성공 처리하지 않는다.
- 입력 오류는 `400 INVALID_BUSINESS_INFORMATION`, 통신·외부 HTTP 오류는 `503 NTS_UNAVAILABLE`다. 원본 국세청 오류 대신 `{ code, message }`를 반환한다. 오류 변환은 상태조회와 같은 방식으로 이 Controller에만 적용한다.
- 이 API는 회원·매장을 저장하거나 가입 권한·서버 검증 토큰을 발급하지 않는다. 실제 가입 처리의 검증·DB 중복 검사와 별개의 조회 API다.
- 목업 진위확인 번호는 `0000000000`·`8888888888`(확인 불가), `7777777777`(휴업), `9999999999`(폐업), 그 외(정보 일치·영업 중)다. 실제 국세청의 번호 판정과 구분한다.

### 회원가입 · 로그인 · 매장 저장

| 요청 | 입력 · 결과 |
|---|---|
| `GET /api/auth/login-id/exists?loginId=...` | `{ exists }` |
| `POST /api/auth/phone-verifications` | `{ name, phone }` → `{ challengeId, expiresAt }` |
| `POST /api/auth/phone-verifications/{challengeId}/confirmations` | `{ name, phone, code }` → `{ verificationToken, expiresAt, name, phone }` |
| `POST /api/auth/signup` | `{ loginId, password, name, phone, phoneVerificationToken, stores: [{ bizRegNo, ownerName, openingDate, bizName }] }` → `201 { memberId, loginId, businessCount }` |
| `POST /api/auth/login` | `{ loginId, password, rememberMe? }` → Access 토큰 + HttpOnly Refresh 쿠키 |
| `GET /api/auth/csrf` | Refresh 쿠키 → `{ csrfToken }` (메모리에만 보관) |
| `POST /api/auth/refresh` | Refresh 쿠키·CSRF 헤더 → Access + 회전한 Refresh 쿠키 |
| `POST /api/auth/logout` | Refresh 쿠키·CSRF 헤더 → 현재 세션 종료·쿠키 삭제, `204` |
| `GET /api/auth/capabilities` | `{ verificationMode, smsReady, phoneChangeAvailable, withdrawalAvailable, withdrawalReason }` |
| `GET /api/me` | JWT 주인의 회원정보 |
| `PATCH /api/me` | `{ name, currentPassword?, password?, passwordConfirm? }` → 저장한 `MemberResponse` |
| `POST /api/me/phone-verifications` | `{ currentPassword, phone }` → `{ challengeId, expiresAt }` |
| `POST /api/me/phone-verifications/{challengeId}/confirmations` | `{ phone, code }` → `{ verificationToken, expiresAt }` |
| `PATCH /api/me/phone` | `{ phone, verificationToken }` → 저장한 `MemberResponse` |
| `GET /api/stores` | JWT 주인의 매장 목록 `Page<StoreResponse>` |
| `GET /api/stores/{storeId}` | 내 매장 상세. 다른 계정은 `403` |
| `PUT /api/stores/{storeId}` | `{ name, category, address, openTime, closeTime, closedDays }` → 저장한 매장. 다른 계정은 `403` |

- 매장 목록의 기본 정렬은 `id`다. `sort`는 `id`, `name`, `bizName`, `bizRegNo`, `ownerName`, `businessOpenedOn`, `verifyStatus`, `verifiedAt`, `category`, `address`, `createdAt`, `updatedAt`만 허용한다. 알 수 없는 칸·중첩 경로·JSON 칸은 `400 INVALID_REQUEST`다. 정렬·페이지 지정 후에도 JWT 주인의 매장만 조회한다.
- 휴대전화는 [SMS 수신 인증](#sms-수신-인증-sens)을 따른다. `MOCK`의 고정 코드는 개발용이며 `aws`·`prod` 프로필에서는 거절한다. `REAL`은 SENS 설정이 준비되어야 하며 실패 시 Mock으로 대체하지 않는다.
- 인증 요청은 3분, 확인 증명은 10분이다. `expiresAt`은 epoch milliseconds다. 증명은 이름·번호에 묶이고 1회만 소비한다. Redis에는 개인정보 대신 HMAC 지문, 증명 원문 대신 해시 키를 저장한다. 코드 오류는 요청별 5회로 제한한다.
- 가입에는 사업자 1~100개가 필요하다. 비밀번호는 영문·숫자·특수문자 포함 8~64자, 공백 제외, UTF-8 72바이트 이하다. BCrypt로 해시한다.
- 가입 서버가 국세청 `/validate`에 전체 목록을 한 번에 보내고 모든 결과의 개수·번호·요청 정보·영업 상태를 확인한다. 화면의 확인 결과는 신뢰하지 않는다. 외부 확인 중 DB 트랜잭션을 유지하지 않는다.
- 확인 후 `AuthSignupPersistenceService` 트랜잭션에서 회원과 `StoreService`의 검증된 매장을 함께 저장한다. 회원 ID는 서버가 생성한다. 동시 가입은 정렬된 PostgreSQL 트랜잭션 잠금과 DB 유일 제약으로 중복을 막는다. 저장 실패 시 전체를 취소하고 휴대전화 증명은 원래 만료 시각 안에서 복원한다.
- 가입의 입력 오류는 `400`, 중복은 `409`다. 인증·매장 Controller 범위의 `AuthExceptionHandler`가 `{ code, message }`를 반환한다. 공용 예외 구현이 생기면 그 계약으로 합친다.
- 매장 기본정보의 시간은 둘 다 비우거나 서로 다른 `HH:mm`으로 입력한다. 마감이 더 이르면 다음 날이다. 휴무는 `mon`~`sun` 중 중복 없이 입력한다. 저장하면 `onboardingStatus.storeBasics=true`다.
- 새로고침 시 [로그인 유지 계약](#로그인-유지--서버-로그아웃)으로 세션을 복원하고 DB 회원·매장을 다시 조회한다.

### 회원정보 조회 · 수정

- `GET /api/me`와 `PATCH /api/me`는 인증된 JWT의 회원 번호만 사용한다. 수정 입력에서 아이디·전화번호·회원 번호·계정 상태·비밀번호 해시는 쓰기 대상이 아니며 추가 필드는 무시한다.
- 이름은 공백을 제거한 뒤 1~50자로 검증한다. 이름 변경은 사업자 대표자 정보나 전화번호 인증 시각을 변경하지 않는다. 아이디는 변경할 수 없다. 전화번호 변경은 [전용 계약](#전화번호-변경)의 현재 비밀번호 확인·새 번호 SMS 인증을 거친다.
- 비밀번호를 바꿀 때만 `currentPassword`·`password`·`passwordConfirm`을 모두 보낸다. 현재 비밀번호를 BCrypt로 확인하고 새 비밀번호의 기존 가입 규칙·UTF-8 72바이트 제한·확인 일치를 검증한다. 비밀번호 원문과 해시는 응답에 넣지 않는다.
- 이름과 비밀번호는 한 트랜잭션으로 저장한다. 비밀번호 재설정과 같은 회원 행 잠금을 사용하며, 잠금을 얻은 뒤에도 현재 계정 상태와 JWT의 자격 버전을 다시 확인한다. 잘못된 현재 비밀번호나 저장 실패 시 이름도 바뀌지 않는다.
- 이름만 수정하면 기존 JWT는 유지된다. 비밀번호를 바꾸면 기존 자격 버전 검증으로 해당 회원의 모든 이전 Access와 Refresh를 거절한다. 다른 계정에는 영향을 주지 않는다.
- 성공은 `200 MemberResponse`, 입력·현재 비밀번호 오류는 `400`, 만료된 자격은 `401`, 저장소 오류는 기존 인증 오류 계약의 `503`이다. DB 저장 성공 후에만 화면에서 성공을 안내한다.

### 비밀번호 재설정 (개발용)

| 요청 | 입력 · 결과 |
|---|---|
| `POST /api/auth/password-resets` | `{ loginId, phone }` → `{ challengeId, expiresAt }` |
| `POST /api/auth/password-resets/{challengeId}/confirmations` | `{ loginId, phone, code }` → `{ resetToken, expiresAt }` |
| `POST /api/auth/password-resets/completions` | `{ resetToken, password, passwordConfirm }` → `204` |

- 실제 SMS 연동 전에는 고정 데모 계정 `demo-office` / `01000009001`, `demo-campus` / `01000009002`, `demo-home` / `01000009003`만 허용한다. DB의 현재 전화번호도 이 가짜 번호와 같아야 한다. 일반 가입 API는 이 데모 ID의 하이픈을 허용하지 않는다.
- 개발용 재설정은 `MOCK` 모드에서만 허용한다. `aws`·`prod` 프로필에서는 `503`으로 거절한다. `REAL`의 일반 계정 흐름은 아래 계약을 따르며 개발용 성공으로 대체하지 않는다.
- 요청은 계정별 10분에 3회, 원격 주소별 10분에 20회다. 프록시 전달 헤더를 신뢰해 제한을 우회하게 하지 않는다. 초과는 `429 RATE_LIMITED`다.
- 계정이 없거나 번호가 다르거나 대상이 아니어도 같은 요청 응답을 반환하며 인증 증명을 발급하지 않는다. Redis에는 개인정보 대신 목적별 HMAC 지문과 내부 ID·자격 버전을 저장한다.
- 요청은 3분·오류 시도 5회, 재설정 권한은 5분·1회다. 가입용 휴대전화 증명과 서로 사용할 수 없다. 인증·재설정 권한 원문과 비밀번호를 로그에 남기지 않는다.
- 새 비밀번호는 가입과 같은 정책·확인 입력을 검증하고 BCrypt로 저장한다. DB 행 잠금과 Redis 증명 소비로 같은 계정에 대한 동시 변경을 한 번만 허용한다. DB 변경 실패 시 비밀번호는 롤백하고 재인증을 요구한다.
- JWT의 `credentialVersion`은 내부 회원 ID·현재 비밀번호 해시의 HMAC이다. 비밀번호를 바꾸면 이전 버전의 JWT는 거절한다. 이전 형식 JWT도 재로그인이 필요하다. 서명·만료 검증도 함께 유지한다. 회원 표에 새 칸은 추가하지 않는다.

### SMS 수신 인증 (SENS)

- `REAL`은 Naver Cloud SENS [SMS v2](https://api.ncloud-docs.com/docs/en/sens-sms-send)를 사용한다. 서비스 ID·NCP Access/Secret Key·등록 발신번호가 모두 필요하다. 공식 [서명 규격](https://api.ncloud-docs.com/docs/en/common-ncpapi)에 따라 메서드·경로·동일 timestamp·Access Key를 HMAC-SHA256/Base64로 서명한다. 외부 클라이언트는 `ExternalApiConfig.sensRestClient`다.
- 설정 변수는 `SENS_SERVICE_ID`, `SENS_ACCESS_KEY`, `SENS_SECRET_KEY`, `SENS_FROM`, `VERIFICATION_MODE=real`이다. 키는 환경변수/Secrets로만 전달한다. SENS 설정의 문자열 표현은 비밀을 가린다. 공급자 오류 원문·인증번호·전화번호·키는 로그나 오류 응답에 넣지 않는다.
- HTTP `202`와 본문의 `statusCode=202`, `statusName=success`, 유효한 `requestId`를 모두 확인한다. 이는 발송 요청 접수다. 코드 확인 전에는 인증 성공이나 권한을 발급하지 않는다. 발송 실패·시간 초과·모순된 응답은 `503`이며 개발용 코드로 대체하지 않는다. 실제 수신 여부는 환경별 실발송으로 별도 검증한다.
- 서버 `SecureRandom`이 6자리 코드를 생성한다. Redis에는 코드의 HMAC과 목적·대상 지문만 저장한다. 코드는 문자 본문으로만 전달한다. 요청 응답·화면에는 코드를 넣지 않는다.
- 기존 인증의 3분 만료·실패 5회 제한과 재설정의 10분당 계정 3회·IP 20회 제한을 사용한다. 실제 SMS는 수신 번호도 10분당 3회로 제한한다. 요청 IP는 서버가 본 주소이며 임의의 전달 헤더로 우회하지 않는다.
- 재발송 예약 시 이전 challenge를 폐기한다. 발송 중인 요청이 있으면 `409`다. 실패 시 이전 코드를 복구하지 않는다. 발송 접수 후에만 확인할 수 있고, 코드 확인·소비는 Redis 원자 연산이다.
- 증명은 `SIGNUP`·`PASSWORD_RESET`·`PHONE_CHANGE` 목적과 대상에 묶인다. 가입 증명 10분, 재설정·번호 변경 증명 5분이며 1회 소비한다. 토큰 원문 대신 HMAC 키를 저장한다. 저장 실패 시 가입은 기존 만료 안에서 복원하지만 비밀번호·전화번호 변경은 재인증한다.

### 일반 계정 비밀번호 재설정

- 위 재설정 API를 `REAL` 모드에서 일반 ACTIVE 계정까지 제공한다. 현재 가입 전화번호와 아이디가 모두 일치하는 경우에만 실제 SMS를 요청한다. 잘못된 정보에도 같은 형태의 challenge 응답을 반환하며 증명은 발급하지 않는다.
- SMS와 재설정 권한은 회원 ID·현재 자격 버전·가입 전화번호·재설정 목적에 묶인다. 다른 계정·가입·번호 변경 증명은 쓸 수 없다. 증명 확인 후 DB 행 잠금 안에서 계정 상태·자격 버전·가입 전화번호를 재확인하고 증명을 소비한다.
- 저장 성공 시 해당 계정의 이전 비밀번호 자격에 속한 Access·Refresh는 거절한다. 여러 증명의 동시 저장도 하나만 허용한다. DB 실패 시 비밀번호를 롤백하고 재인증을 요구한다. 실제 SMS가 준비되지 않으면 `503`이다. MOCK의 데모 제한은 그대로 유지한다.

### 전화번호 변경

- JWT의 회원 ID만 사용한다. `POST /api/me/phone-verifications`에서 현재 비밀번호로 재인증하고 새 번호로 SMS를 요청한다. 외부 발송 동안 DB 트랜잭션을 유지하지 않는다.
- 확인한 증명은 회원 ID·자격 버전·기존 전화번호·새 전화번호·PHONE_CHANGE 목적에 묶인다. 코드를 확인한 것만으로 DB를 변경하지 않는다. `PATCH /api/me/phone`에서 행 잠금 후 증명을 검증·소비하고 `phone`·`phone_verified_at`만 저장한다.
- 다른 회원·번호·목적의 증명이나 비밀번호·번호 변경 전의 증명은 거절한다. 실패 시 DB를 롤백한다. MOCK으로 전화번호 변경을 허용하지 않는다. SMS 수신 확인이며 명의·실명 확인은 수행하지 않는다.

### 로그인 유지 · 서버 로그아웃

- Access 30분·Refresh 14일의 기존 설정을 사용한다. Access는 메모리의 Bearer 토큰, Refresh는 호스트 전용 `nansogong-refresh` HttpOnly 쿠키다. Path는 `/api/auth`다. `rememberMe=true`만 남은 세션 기간을 Max-Age로 설정하며 미선택은 브라우저가 관리하는 세션 쿠키다.
- Redis에 세션 ID·회원 ID·자격 버전·Refresh HMAC·회전 이력·절대 만료 시각을 둔다. Refresh 원문은 저장하지 않는다. 회전해도 최초 14일 만료를 연장하지 않는다. Access는 Redis 세션 상태와 기존 `credentialVersion`을 모두 검증한다. 이전의 sid 없는 JWT는 재로그인이 필요하다.
- Refresh는 원자적으로 회전한다. 이미 사용한 진짜 토큰의 재사용은 그 세션만 종료한다. 임의의 잘못된 토큰으로 다른 세션을 종료할 수 없다. 종료·만료·재사용된 세션은 아직 JWT 만료 전이어도 Access와 Refresh를 거절한다. 비밀번호 변경·LOCKED·WITHDRAWN 상태도 갱신 시 DB에서 재검사한다.
- `GET /api/auth/csrf`가 현재 Refresh에 묶인 HMAC 토큰을 반환한다. 갱신·로그아웃에는 같은 쿠키와 `X-CSRF-Token`·`X-Nansogong-Auth: 1`을 요구한다. 로그인도 `X-Nansogong-Auth: 1`을 요구해 단순 폼 요청을 거절한다. Origin이 있으면 서버가 확인한 요청의 scheme·host·port가 같은 출처이거나 CORS의 정확한 허용 목록에 있어야 한다. 임의의 `Forwarded`·`X-Forwarded-*`로 허용 출처를 결정하지 않는다. 쿠키 인증 전용 필터에서 확인하며 Bearer 전용 업무 API에는 쿠키로 접근 권한을 주지 않는다.
- Swagger의 로그인·갱신·로그아웃에는 필수 헤더 입력을 표시한다. `X-Nansogong-Auth`의 기본값은 `1`이다. 갱신·로그아웃의 `X-CSRF-Token`에는 같은 브라우저 쿠키로 `/api/auth/csrf`에서 방금 조회한 값을 입력한다. 인증 Controller에는 전역 Bearer 요구를 붙이지 않는다. 로그인 응답의 Access를 Authorize에 입력하면 업무 API를 확인할 수 있다.
- 쿠키·Access·CSRF 응답은 `Cache-Control: no-store`다. CORS는 기존 정확한 Origin·credentials 설정을 유지한다. 현재 로컬·dev HTTP는 Secure=false가 기본이며 HTTPS 환경은 true로 명시한다. SameSite 기본 Lax, 서로 다른 사이트가 필요한 환경만 None+Secure=true로 명시한다. 관련 변수는 [환경변수 목록](../../infra/secrets/README.md#키-목록)을 따른다.
- 로그아웃은 현재 쿠키의 세션을 종료하고 동일 속성의 만료 쿠키를 반환한다. 해당 세션의 모든 Access도 차단한다. 다른 기기 세션을 일괄 종료하지 않는다. 저장소 오류는 인증을 허용하지 않으며 로그아웃 성공으로 표시하지 않는다.
- JWT 검증에는 회원 자격 DB 조회와 Redis 세션 조회가 각각 필요하다. Redis 연결 장애 시 Bearer 보호 API는 `401`, 쿠키 조회·갱신·로그아웃은 저장소 접근 지점에서 `503`으로 실패한다. 세션이 삭제·만료된 경우의 `401`과 구분한다. 토큰 없는 공개 API는 Redis 장애만으로 일괄 `401` 처리하지 않는다.

### 회원탈퇴

- 탈퇴·데이터 보존 정책은 미정이다. `withdrawalAvailable=false`이며 탈퇴 실행 API·데이터 삭제를 제공하지 않는다. 화면은 준비 중 사유를 표시한다.
- 결정할 항목은 회원 개인정보·매장·연관 데이터의 보존/삭제 범위와 기간, 재가입·사업자번호 재사용 허용 여부, 진행 중 업무 처리다. 다른 도메인 데이터를 임의로 변경하지 않는다. 현재 계정 상태가 WITHDRAWN이면 기존 로그인·Access·Refresh를 거절한다. 상태 검증 테스트가 탈퇴 기능 구현을 뜻하지 않는다.

## 테스트

- 기능마다 **흐름 테스트를 최소 1개** 만든다 (07_cicd `TransferFlowTest` 처럼). Testcontainers를 쓰므로 Docker가 필요하다.
- AI 호출은 mock으로 바꾼다.
- 오늘 누적 매출의 테스트 주문은 한국 자정처럼 조회 전에 발생한 시각으로 만든다. 조회 시각에 따른 집계 경계는 테스트 안의 고정 `Clock`으로 자정·오전·정오·밤을 확인하고 실제 실행 시간을 기다리지 않는다. 미래 주문 제외 조건은 유지한다.
- 실행: `cd backend && ./gradlew test`. 커밋 전 최소 확인: `./gradlew compileJava`

## 매장 자금 계획 조회 · 계산

- `POST /api/stores/{storeId}/sales/funds-plan`은 소유권 확인 후 REPEATABLE_READ에서 정산 예정·등록 비용·월 매출·저장된 매출 예측을 읽어 계산한다. 은행 잔액·거래·비용 원본은 변경하지 않는다. 잔액을 URL에 넣지 않는다.
- 입력은 `days`(7·30), 선택적 `openingBalance`, `operatingMinimum`(기본 0), `reservePercentage`(0~100), 함께 넣는 `depositDelayDays`(0~14)·`receiptPercentage`(0~100), `expenseDates[{expenseId,paymentDate}]`, `additionalExpenses[{label,date,amount}]`다. 결제일은 한국 오늘부터 30일 안이며 비용 번호는 해당 매장의 현재 미결제 비용만 허용한다. 금액은 BigDecimal, 입력 오류는 `400 SALES_FUNDS_INVALID_REQUEST`다.
- 응답 `source=STORE_RECORDS`는 `asOfDate`·`through`·`days`·`fetchedAt`·`includedAccounts`, `settlements`(오늘·이번 주 남은 예정액/건수·확인할 정산 건수·연체 미입금 `overdueAmount/overdueCount`·일자/채널별 내역), `expenses`·`undatedExpenses`, `monthSales`·`receivedSalesDays`·`reserveAmount`·`parkingAmount`, `forecastSales`·`missingForecastDays`, `projection`·`registeredProjection`, 일자별 `calendar`, `notices`를 제공한다.
- 예측 입금 비율이 없거나 0이거나 입금 지연으로 기간 내 예측 입금이 없으면 예측 서비스를 호출하지 않는다. 이전 달의 은행 미연결 APPLIED 비용도 결제일 확인 대상으로 읽는다. 지난 미입금 정산은 별도 안내하며 확인 없이 잔액에 합산하지 않는다. 당월 자료 수신일이 한국 오늘의 일자 수보다 적으면 `reserveAmount/parkingAmount`는 null이다.
- `projection`은 입력 잔액·운영 기준·최저 잔액/날짜·최초 부족일·부족액·여유액·마지막 잔액을 제공한다. 잔액 미입력은 `NEEDS_BALANCE`, 필요한 매출 예측 누락은 `FORECAST_INCOMPLETE`와 null이다. `registeredProjection`은 정산·지출만 반영한 별도 계산이다. 산식과 수신/결제일 경계는 [매장 자금 계획](domain.md#매장-자금-계획)을 따른다.

## 데모 금융 상품 후보 조회

이전 화면의 호환 API다. 현재 자금 화면에서는 호출하지 않는다.

- `GET /api/stores/{storeId}/sales/finance-guidance?days=7&purpose=OPERATING&prerequisite=UNKNOWN`은 소유권 확인 후 독립 데모 자금을 계산한다. `days`는 7·30, `purpose`는 `OPERATING`·`INTERIOR`·`REFINANCE`, 용도 조건 `prerequisite`는 `UNKNOWN`·`MET`·`NOT_MET`다. 조건 선택은 시연 가정이며 실제 자격 확인이 아니다.
- 응답은 `{ source: "DEMO", method: "RULES", asOfDate, days, purpose, prerequisite, projection, candidates, candidateReason, notices }`다. `projection`은 `status`, 시작·운영 기준·정산 합계·지출 합계·마지막·최저 잔액, 최저 날짜·첫 부족 날짜·부족액·여유액·날짜별 `points`를 제공한다. 누락·날짜 불일치는 `UNAVAILABLE`와 null이며 후보를 주지 않는다.
- 후보는 상품 ID·이름·용도·설명·`evidence`(필요 날짜·최저 날짜·부족액·운영 기준·용도)·미확인 조건·공식 URL·`checkedOn`을 포함한다. 후보 없음 사유는 `SCENARIO_INCOMPLETE`·`NO_SHORTFALL`·`PURPOSE_REQUIREMENT_NOT_MET`·`NO_MATCHING_PRODUCT`다. 금리·개인 승인 한도·가입 가능 여부는 제공하지 않는다.
- 산식·입력 경계는 [금융 안내 시연 기준](domain.md#금융-안내-시연-기준)을 따른다. `SalesFinanceScenarioService`는 기간별로 시작 잔액이 다른 독립 시연 금액을 한국 오늘의 상대 날짜로 제공하고, `SalesFinanceCalculator`는 BigDecimal로 계산한다. `SalesFinanceProductCatalog`는 공식 설명을 수동 확인한 목록이며 요청 중 은행·CODEF·AI를 호출하거나 DB에 거래를 저장하지 않는다.
- 조건은 controller의 `@Valid @ModelAttribute SalesFinanceGuidanceRequest`로 바인딩한다. 기간은 7·30으로 검증하고 용도·시연 조건은 enum으로 받는다. 바인딩·검증 오류는 `400 SALES_FINANCE_INVALID_REQUEST`다. service는 검증된 조건을 사용하며 요청 문자열 목록을 다시 검사하지 않는다.
- 날짜·기간·행 누락 등 시나리오 검증은 `SalesFinanceCalculator` 한 곳에서 요청 기준일·기간과 함께 수행한다. 필수 조건 불충족의 후보 제외는 service만 담당하고 catalog는 용도만 비교한다.
- `SalesFinanceGuidanceException`은 `BusinessException`으로 400·403·503을 전달하고 `GlobalExceptionHandler`만 `{ code, message }`로 변환한다. `SalesExceptionHandler`의 적용 대상에는 이 controller를 넣지 않는다. 다른 매장은 `403 FORBIDDEN`, 소유권 조회의 일시 DB·트랜잭션 시작 장애는 `503 UNAVAILABLE`이며, 소유권을 확인하지 못한 상태에서 가짜 안내를 반환하지 않는다. 계산·후보 선택 자체는 DB 트랜잭션을 열지 않는다.

## 저장 계좌 조회 · 집계 설정

저장 계좌 관리는 `SalesBankAccountService`가 담당한다. 업무 규칙은 [저장 계좌 조회·집계 설정](domain.md#저장-계좌-조회--집계-설정)을 따른다.

| 요청 | 응답 |
|---|---|
| `GET /api/stores/{storeId}/sales/bank-accounts?page=&size=` | `{ source: "STORED_RECORDS", accounts: Page<SalesBankAccountResponse>, connections: IntegrationConnectionResponse[] }`. 기본 20개·최대 100개이며 계좌 ID 오름차순이다. 포함/제외·해지 계좌를 모두 조회한다 |
| `PATCH /api/stores/{storeId}/sales/bank-accounts/{accountId}` | `{ included: boolean }` → `SalesBankAccountResponse`. 포함 여부를 원하는 값으로 저장한다 |

- 계좌 응답 칸은 `accountId`, `institutionName`, `accountMask`, `alias`, `included`, `status`다. 계좌 식별자 원문·인증 참조·잔액·잔액 시각은 응답에 넣지 않는다. 연동 상태는 기존 서비스 응답을 재사용한다.
- 오류는 `{ code, message }`다. 잘못된 설정·JSON·100개 초과 페이지 크기는 `400 INVALID_REQUEST`, 남의 매장은 `403 FORBIDDEN`, 소유 매장에서 찾을 수 없는 계좌는 `404 SALES_BANK_ACCOUNT_NOT_FOUND`, DB 일시 장애는 `503 UNAVAILABLE`다.
- `SalesExceptionHandler`의 본문 형식·검증 오류는 적용 대상 매출 API에 공통 안내 `요청 본문과 입력값을 확인해 주세요`를 반환한다.
- `SalesCashflowService.getCashflow`는 REPEATABLE_READ로 최초 거래일과 날짜별 입출금 합계를 같은 스냅샷에서 조회한다. 조회 도중 계좌 포함 설정이 바뀌어도 한 응답에 섞이지 않는다. 외부 트랜잭션에 참여하면 그 격리 수준을 따르므로 호출 측에서도 필요한 격리 수준을 정한다.
- API는 서버 저장 자료를 조회·설정하며 외부 은행이나 CODEF를 호출하지 않는다. 테이블 구조는 바꾸지 않는다.

## 운영 비용 등록 · 관리

- 비용 API의 기본 경로는 `/api/stores/{storeId}/sales/expenses`다. 모든 service 진입에서 `StoreService.checkOwner`를 확인한다. 비용 원본 · 반영 상태 · 월별 확인을 제공하며 원가율 · 예상 이익 수치 계산과 프론트 변경은 포함하지 않는다.

| 메서드 · 하위 경로 | 입력 · 응답 |
|---|---|
| `POST /` | `{ category, amount, periodStart, periodEnd, allocation, memo? }` → `201 ExpenseResponse`. `Idempotency-Key` 필수. 같은 키 · 같은 최초 입력은 현재 비용을 `200`으로 반환하고, 같은 키 · 다른 입력은 `409` |
| `GET /?from=&to=&category=&status=&page=&size=` | 적용 기간이 겹치는 비용의 `Page<ExpenseResponse>`. 분류 · 상태는 선택, 기본 20개 · 최대 100개, 적용 시작일 · 번호 내림차순 |
| `GET /{expenseId}` · `PUT /{expenseId}` | 단건 조회 · 전체 편집. PUT 입력은 수동 등록과 같은 필드. 출처 · 은행 거래 번호 · 상태는 이 입력으로 바꾸지 않는다 |
| `PATCH /{expenseId}/status` | `{ status: APPLIED 또는 EXCLUDED }`. APPLIED 요청 시 중복을 재검사하며 후보가 있으면 DUPLICATE_CANDIDATE를 반환한다. 별개 비용 확정은 SEPARATE로 한다 |
| `GET /{expenseId}/duplicate-candidates` | 같은 비용 후보 `Page<ExpenseResponse>` |
| `POST /{expenseId}/duplicate-resolutions` | `{ decision: SAME, targetExpenseId }` 또는 `{ decision: SEPARATE }`. SAME은 기존 반영 비용으로 연결 · 후보 제외, SEPARATE는 별개로 반영. SAME 재시도는 같은 대상이면 기존 결과 |
| `PUT /{expenseId}/bank-transaction` | `{ bankTransactionId }`. 기존 비용에 출금 연결. 같은 연결 재시도는 기존 결과 |
| `GET /bank-transactions?from=&to=&page=&size=` | 조회 포함 계좌의 출금 `Page<ExpenseBankTransactionResponse>`. 실제 금융 수집은 하지 않는다 |
| `PATCH /bank-transactions/{bankId}/category` | `{ category }`. RENT · PAYROLL · FEE · UTILITY · OTHER · SUPPLIER_PAYMENT만 확인 가능. 연결 비용의 분류 또는 제외 상태와 함께 변경 |
| `POST /bank-transactions/{bankId}/expenses` | `{ category, periodStart?, periodEnd?, allocation?, memo? }`. `Idempotency-Key` 필수. 금액은 출금에서 읽고, 기간 3개를 모두 생략하면 한국 시간 출금일 하루 · ON_DATE |
| `PUT /{expenseId}/payroll-replacements` | `{ parts: [{ bankTransactionId, memo? }, …] }` → 개별 비용 배열. 2~100개의 서로 다른 출금, 기존 급여 합계와 금액 일치. 원래 기간 · 배분 방식 유지. 동일 요청 재시도는 기존 교체 결과 |
| `GET /confirmations?year=&month=` | `{ storeId, year, month, confirmations: [5개 분류 확인 상태] }` |
| `PUT /confirmations/{year}/{month}/{category}` | `{ status: UNCONFIRMED 또는 CONFIRMED 또는 NOT_APPLICABLE }` → 확인 상태. 누가 · 언제 확인했는지 서버가 기록 |
| `GET /period?from=&to=` | 분석 · 캘린더 공용 원본 조회. `{ storeId, from, to, fetchedAt, expenses, confirmations, unconfirmed }` |

- 날짜는 0001~9999년의 ISO 날짜이며 조회 기간은 양 끝 포함 최대 366일이다. 비용 적용 기간은 조회 기간보다 길 수 있다. ON_DATE는 하루여야 한다. 금액은 0 이상 `DECIMAL(19,2)` 범위, 메모는 최대 255자다. `Idempotency-Key`는 영문 · 숫자로 시작하는 1~100자의 영문 · 숫자 · `._:-`다. 키/최초 입력 지문은 매장별로 고정한다.
- `ExpenseResponse`는 `{ expenseId, storeId, category, amount, periodStart, periodEnd, allocation, source, status, bankTransactionId, bankDate, memo, duplicateOfExpenseId, replacesExpenseId, createdAt, updatedAt }`다. `bankDate`는 한국 시간 출금일, `periodStart` · `periodEnd`는 비용 적용일이다. 금액은 배분 전 원본이며 이 API에서 매출과 합산하거나 예상 이익을 계산하지 않는다.
- `getPeriod`는 APPLIED 비용과 조회에 걸친 모든 월의 5개 분류 확인 상태를 제공한다. 단독 호출은 REPEATABLE_READ로 같은 스냅샷을 사용한다. 외부 트랜잭션에서 호출하면 외부 격리 수준을 따르므로 매출 · 원가와 같은 스냅샷이 필요하면 호출 측에서 격리 수준을 정한다. `unconfirmed`는 UNCONFIRMED인 월 · 분류 목록이다. 금융 연동 없이 수동 비용만 있어도 조회할 수 있다. 비용 목록이 빈 것만으로 모든 비용이 실제 0임을 확정하지 않는다.
- 새 연결을 선택하는 출금 목록은 조회 포함 계좌만 제공한다. 이미 비용에 연결한 출금은 계좌가 조회 제외로 바뀌어도 기존 비용의 조회 · 편집에 사용할 수 있다.
- 은행 분류 · 연결은 기존 입출금 조회와 분리된 `ExpenseBankService`를 통해 처리한다. 은행 거래 원본의 날짜 · 금액 · 적요는 바꾸지 않는다. 분류 수정은 `category_source=OWNER`로 기록하고, 연결된 비용의 분류와 월별 확인도 같은 트랜잭션에서 갱신한다. 재료 구매 대금으로 바꾸면 연결 비용은 EXCLUDED가 된다. 발주 번호가 연결된 출금은 재료 구매 대금 이외로 재분류하거나 비용에 넣지 않는다.
- 생성 · 수정 · 연결 · 중복 확인 · 급여 교체 · 월별 확인은 매장 단위 트랜잭션 advisory lock(namespace `139`)을 먼저 획득한다. 은행 거래 행 잠금과 유일 제약도 적용한다. 급여 교체와 중복 병합의 연결 이동은 한 트랜잭션이며 실패하면 전체 롤백한다. 기존 비용으로 병합된 후보나 급여 분리 전 원본은 다시 편집/반영할 수 없다.
- 오류는 비용 전용 `ExpenseExceptionHandler`의 `{ code, message }`다. 입력은 `400 EXPENSE_INVALID_REQUEST`, 다른 매장은 `403 FORBIDDEN`, 없는 비용/같은 매장이 아닌 비용은 `404 EXPENSE_NOT_FOUND`, 연결할 수 없는 은행 거래는 `404 EXPENSE_BANK_TRANSACTION_NOT_FOUND`다. 입금 연결은 `400 EXPENSE_OUTGOING_REQUIRED`, 재료 구매는 `400 EXPENSE_SUPPLIER_PAYMENT_EXCLUDED`다.
- 충돌은 `409`이며 `EXPENSE_REQUEST_KEY_REUSED`, `EXPENSE_BANK_ALREADY_LINKED`, `EXPENSE_BANK_LINK_CONFLICT`, `EXPENSE_DUPLICATE_MISMATCH`, `EXPENSE_NOT_CANDIDATE`, `EXPENSE_ALREADY_REPLACED`, `EXPENSE_PAYROLL_ALREADY_REPLACED`, `EXPENSE_PAYROLL_SPLIT_NOT_ALLOWED`, `EXPENSE_POSITIVE_COST_EXISTS` 등 사유 코드를 준다. DB 일시 장애는 `503 EXPENSE_UNAVAILABLE`, 그 밖은 `500 EXPENSE_INTERNAL_ERROR`다. DB 예외 원문 · 금융 적요 · 비용 메모를 오류 로그나 응답에 넣지 않는다.

- 중복 재판정 시점과 별개 비용 확인 유지 조건은 [운영 비용 규칙](domain.md#운영-비용-등록--확인)을 따른다. 은행 거래 응답의 category · categorySource는 기존 BankTransaction enum을 사용하며 JSON 코드는 유지한다. 예상하지 못한 오류는 예외 종류와 스택 맨 위 코드 위치만 기록한다.

## 하루 결제 수단 조회

- `GET /api/stores/{storeId}/sales/days/{date}`는 기존 하루 매출 응답에 `payments: { available, basis, methods }`를 추가한다. `basis`는 `STORED_POS_PAYMENT_RECORDS`다. `methods`는 `{ method, approvedAmount, canceledAmount, approvedCount, canceledCount }` 목록이다. 금액은 저장된 결제 금액의 소수 자릿수를 보존한다.
- 주문의 한국 영업일과 같은 매장의 `sales_payment`를 수단별로 조회한다. 결제 기록이 없으면 `available=false, methods=[]`이며 0원으로 채우지 않는다. 결제 행이 실제 0원이면 기록으로 표시한다. 업무상 해석은 [매출 집계](domain.md#매출-집계)를 따른다.
- 하루 상세는 요청에서 한 번 얻은 기준 시각을 판매·전일/전주 비교·시간대·결제에 함께 전달하고 `REPEATABLE_READ`로 읽는다. 기준 이후 주문·승인은 제외하며, 취소 예정 기록은 취소 시각 전까지 승인으로 집계한다. 취소 시각이 확인된 경우만 취소액·취소 건수에 포함한다.

## 홈 통합 조회

`HomeReadService`는 기존 매장 · 매출 · 재고 · 발주 · 날씨 · 공휴일 · 행사 service의 조회 결과만 조합한다. 다른 도메인의 repository를 읽거나 제안 · 승인 · 실행 · 재고를 저장하지 않는다. 모든 진입에서 매장 소유권을 먼저 확인하고, 외부 API를 기다리며 DB 트랜잭션을 유지하지 않는다.

## 기간 결제·환불 합계

- 단계별 공개 매출 AI 시작·조회는 `/agent/sales-analysis/staged`를 사용하며 DIAGNOSIS/ACTIONS가 필수다. 이전 Spring의 공통 주소로 단계가 삭제된 통합 유료 요청을 보내지 않는다. 기존 COMBINED 주소는 유지한다.
- 단계별 매출 AI 접수는 `/jobs/sales-staged`를 써서 이전 API의 입력 삭제를 막는다. 맥락은 `X-Sales-Workflow-Version: 1` 헤더를 검사하고 이전 워커의 요청은 집계 전에 409로 거절한다. COMBINED는 이전 계약을 유지한다.
- 공개 매출 현황은 `SalesSummaryService.getOverview`로 대시보드 확장 집계를 조회한다. 요청마다 `Clock`의 현재 시각을 한 번 고정해 모든 집계에 전달하며 미래 주문·승인·취소는 발생 전 합계에 넣지 않는다. 기존 내부 계약 `getSummary`는 매출·추이·비교만 반환하며 `overview`·`payments`는 null이다. 시간대 추이를 명시하지 않은 내부 조회는 시간대·유형·결제 집계를 실행하지 않는다. 홈·AI·예측의 기존 호출은 이 경량 계약을 유지한다.

- `GET /api/stores/{storeId}/sales/summary`의 `payments`는 `{ basis, totals, comparison }`이다. 기존 매출 합계·추이·비교 계약은 유지한다. `basis=STORED_POS_PAYMENT_RECORDS`이며 날짜는 원 주문의 한국 영업일이다. 기준·비교 기간과 매출은 같은 `REPEATABLE_READ` 스냅샷으로 읽는다.
- `totals`는 `{ status, paymentAmount, refundAmount, recordCount, orderCount, coveredOrderCount }`다. `paymentAmount`는 현재 `APPROVED` 결제 합계, `refundAmount`는 `CANCELED` 결제 합계다. 합계 후 원 단위 반올림한다. 주문·항목의 기본값 `refunded_amount`나 판매 취소액으로 대체하지 않는다. 판매 항목을 조인하지 않으며 주문·결제의 매장을 모두 제한한다.
- 기록이 없으면 `NOT_RECEIVED`, 결제 기록 없는 주문이 있으면 `PARTIAL`, 부분 환불 주문·음수 결제·취소 시각 누락/역전·전액 환불 주문에 승인 결제가 남아 있으면 `UNVERIFIED`다. 이때 두 금액은 null이다. 그 밖은 `RECEIVED`이며 실제 0원 기록과 미수신을 구분한다. 주문이 없는 날도 결제 수집 완료 근거가 없으므로 0원으로 확정하지 않는다. `RECEIVED`는 저장 기록의 조회 가능 상태이며 전체 결제 수집 완료나 분할 결제 누락 없음을 보증하지 않는다.
- `comparison`은 비교 기간을 주었을 때만 `{ from, to, totals, paymentAmount, refundAmount }`다. 두 증감 필드는 기존 `Change { amount, rate }` 규칙을 사용한다. 어느 한쪽이 미확인이면 증감도 null이다. 실제 POS 주문별 결제 조회·취소 갱신 연결과 검증은 수집기에서 수행한다. 공급자 필드는 [토스플레이스 결제 API](https://docs.tossplace.com/reference/open-api/payment.html)의 `id`, `orderId`, `state`, `amount`, `approvedAt`, `cancelledAt`를 기준으로 하며 판매 저장만으로 결제 행을 생성했다고 보지 않는다.

| API | 응답과 기준 |
|---|---|
| `GET /api/stores/{storeId}/home` | `{ storeId, storeName, businessDate, timezone, fetchedAt, comparisonBasis, sales, weather }`. 한국 기준 오늘 매출과 지난주 같은 요일 하루 전체를 비교한다. `comparisonBasis=SAME_WEEKDAY_LAST_WEEK_FULL_DAY`이며 오늘은 진행 중이다. 매출은 기존 `SalesSummaryResponse`, 날씨는 예보 원천 · 목업 여부 · 발표/예보/수집 시각을 가진 기존 `WeatherResponse`를 보존한다 |
| `GET …/home/briefing?inventoryPage=0&inventorySize=20&receivingPage=0&receivingSize=20` | `{ storeId, businessDate, fetchedAt, summarySource, dataSummary, inventory, receiving, aiAnalysis, suggestions }`. 재고와 미입고 발주의 페이지 번호·크기를 각각 지정한다. 재고는 사용 중 품목의 `CHECK_NEEDED → SHORTAGE → NOT_INITIALIZED` 순, 같은 상태는 이름 · 번호 순으로 전체를 정렬한 뒤 자른다. 미입고 발주는 `REQUESTED` · `ACCEPTED` · `SHIPPING` · `PARTIALLY_RECEIVED`, 등록 시각 · 번호 내림차순이다. 미입고 · 입고 예정은 실제 도착을 뜻하지 않는다 |
| `GET …/home/calendar?year=&month=&radiusMeters=3000&page=0&size=20` | `{ storeId, year, month, radiusMeters, fetchedAt, complete, entries, sources }`. 전국 공휴일 · 반경 안 행사 · 조회 월의 미입고 발주 예정일을 합친 뒤 시작일 · 출처별 고유 번호 순으로 페이지를 자른다. `entries`는 `Page<HomeCalendarEntry>`다 |

- `sales` · `weather` · `inventory` · `receiving`은 `{ available, data, error: { code, message } }`다. 조회 실패는 `available=false, data=null`이며 성공한 빈 목록/실제 0과 구분한다. 매출을 수신하지 못한 날의 금액 · 주문 건수는 기존 `null`을 유지한다. 도메인에서 정의한 조회 오류 · DB 접근 실패 · 트랜잭션 시작 실패(`CannotCreateTransactionException`)는 해당 출처의 미확보로 처리하고 다른 정상 결과를 유지한다. 권한 오류는 부분 성공으로 바꾸지 않고 403으로 거절하며, 예상하지 못한 프로그래밍 오류는 전체 500으로 드러낸다.
- `NO_THRESHOLD`만인 품목은 기준 산정이 필요한 상태이므로 사장님 조치 대상 목록·건수에서 제외한다. 추정 재고가 0 이하이거나 초기 재고가 없으면 기존 재고 상태 판정에 따라 `SHORTAGE` · `CHECK_NEEDED` · `NOT_INITIALIZED`로 포함한다.
- `comparisonBasis`는 같은 시간대 비교가 아니다. 영업 중인 오늘의 누적값과 지난주 같은 요일 하루 전체의 차이를 단독으로 매출 개선/악화로 표시하지 않는다. 화면은 비교 기간과 오늘이 진행 중임을 함께 안내한다. 동시간대 집계는 매출 도메인의 별도 계약으로 구현한다.
- `dataSummary`는 실제 조회 건수로 만든 서버 사실 요약(`summarySource=SERVER_DATA`)이다. LLM 생성문 · 예측 · 실제 재고 실사로 표시하지 않는다. 절약 시간 · 판매처 비교 횟수 · 발주안 생성 건수 · 매출 효과를 만들어 넣지 않는다. `aiAnalysis` 는 홈 AI 운영 분석 결과 · 진행 · 실패 · 오래됨(`AgentHomeAnalysisResponse`, 조회 실패만 `HOME_AI_ANALYSIS_UNAVAILABLE`), `suggestions` 는 결정 대기 제안 최대 5개(`Page<AgentSuggestionResponse>`, 조회 실패 `HOME_SUGGESTION_UNAVAILABLE`)다. AI 결과는 `dataSummary` 와 섞지 않는다 ([domain.md 홈 AI 운영 분석](domain.md#홈-ai-운영-분석-165)).
- 캘린더 항목은 `{ id, type, source, mock, title, startDate, endDate, purchaseOrderId, externalId }`다. `type`은 `HOLIDAY` · `EVENT` · `DELIVERY`, `source`는 `KASI` · `TOUR_API` · `PURCHASE_ORDER`다. 공휴일을 매장 휴무로 단정하지 않는다. 쿠폰 일정 · 직접 입력 일정 · 소비기한은 이 API가 임의로 만들지 않는다.
- `sources[]`는 출처별 `{ source, available, mock, fetchedAt, omittedCount, error }`다. 행사 좌표가 없어 제외된 건수도 보존한다. 출처 실패 또는 좌표 미확보가 있으면 `complete=false`이며 `entries.totalElements`는 확보한 일정의 수다. `complete`는 설정된 출처를 모두 조회했는지이며, 목업 여부와는 별개다. 출처별 원천 수집 시각은 `fetchedAt`에 남고 전체 결과가 하나의 DB 스냅샷이라는 의미는 아니다.
- 입고 예정일 조회는 미입고 발주를 100개씩 최대 1,000개 읽는다. 초과하거나 조회 중 건수/페이지 중복이 바뀌면 해당 출처를 `HOME_CALENDAR_LIMIT_EXCEEDED` · `HOME_CALENDAR_DATA_CHANGED`로 미확보 처리한다. 일부 발주만 받아 놓고 전체 일정처럼 표시하지 않는다.
- 연도는 1000~9999, 월은 1~12, 반경은 1~20000m, 페이지는 0 이상, 크기는 1~100이다. 입력 오류는 `400 HOME_INVALID_REQUEST`, 권한은 `403 FORBIDDEN`, 전체 조회의 DB 장애는 `503 HOME_UNAVAILABLE`, 예상하지 못한 오류는 `500 HOME_INTERNAL_ERROR`다. 오류 본문은 `{ code, message }`이며 공급자 · DB 예외 원문을 노출하지 않는다.
- 공개 홈 API는 사용자 JWT 전용이다. AI 워커의 내부 인증 · 작업 범위 · 요약 저장은 별도 계약으로 연결하며 공개 응답 전체를 LLM 입력으로 전달하지 않는다. 프론트의 호출 교체는 이 백엔드 계약과 별도다.


## 예상 매출 조회

- `GET /api/stores/{storeId}/sales/forecast?from=&to=`는 `SalesForecastService`가 제공한다. 산식·누락·경계·반올림은 [예상 매출](domain.md#예상-매출)을 따른다. 기간은 0001~9999년, 양 끝 포함 최대 366일이다. 오류는 기존 `SalesExceptionHandler`의 `{code,message}`다.
- 응답은 `{storeId,from,to,today,asOf,actualThrough,status,priceAsOf,modelVersions,actual,forecast,totals,coverage,limitations,assumptions}`다. status는 COMPLETE·PARTIAL·UNAVAILABLE이며 요청 범위의 확보 상태다.
- 날짜 행은 `{date,amount,receivedAmount,expectedMenus,receivedMenus,missingMenuIds,oldestDataAsOf,latestDataAsOf,dataAgeDays}`다. 실제 행의 메뉴/예측 메타데이터는 비워 둔다.
- totals는 `{actualAmount,forecastAmount,total,receivedActualAmount,receivedForecastAmount}`다. 앞 세 값은 전체가 확보됐을 때만 주고 뒤 두 값은 확보 부분의 합이다. 구간이 아예 없으면 합산 기준값 0을 주며 화면은 구간 없음을 안내한다.
- coverage는 `{actualDays,receivedActualDays,forecastDays,completeForecastDays,expectedMenus,availableForecastFrom,availableForecastTo}`다. availableForecastFrom/To는 일부 메뉴라도 있는 날짜의 최솟값/최댓값이며 사이 날짜가 모두 확보됐다는 뜻은 아니다.
- limitations는 GROSS_CURRENT_PRICE_ESTIMATE·AGGREGATE_UNCERTAINTY_NOT_AVAILABLE·LATEST_RUN_STATUS_NOT_AVAILABLE·ACTUAL_SALES_NOT_FULLY_RECEIVED·NO_ON_SALE_MENUS·EARLIER_DATA_INCLUDED·MIXED_DATA_AS_OF·FORECAST_NOT_FULLY_AVAILABLE 중 해당 항목이다. 하한·상한 필드는 제공하지 않는다.

## 쿠폰 수정 · 취소

기준 경로는 `/api/stores/{storeId}/coupons/{couponId}`다. 모든 메서드는 매장 소유권을 먼저 확인한다.

| API | 요청 · 응답 |
|---|---|
| `GET /management` | `{coupon: CouponResponse, conditions, history: CouponResponse[]}`. 선택 버전부터 원 쿠폰까지 이력을 제공한다 |
| `POST /revisions` | 필수 `Idempotency-Key`(1~100자), `{condition: CouponConditionRequest, expectedRevision, reason?}`. 최종 확인 후 현재 조건을 검증하고 새 승인·쿠폰·POS 반영 실행을 원자적으로 저장한다. 새 버전은 201이며 응답은 management와 같은 모양이다. 같은 키·본문 재전송은 200과 같은 결과, 다른 본문은 409다 |
| `POST /cancellations` | 최종 확인한 쿠폰을 STOPPED로 바꾸고 승인 이력을 남긴다. 응답은 CouponResponse다. 반복 취소는 같은 결과이며 승인 이력을 추가하지 않는다 |

- 관리 상태는 ACTIVE·STOPPED·REPLACED이며 POS 반영 상태와 구분한다. 수정 결과는 새 couponId·증가한 revision·parentCouponId를 갖는다. 다른 매장 403, 없는 쿠폰 404, 종료·취소·대체된 쿠폰 수정이나 버전 불일치는 409, 조건 검증 실패는 422 + validation이다.
- 수정·취소와 AI 승인은 같은 매장 잠금으로 검증·저장을 직렬화한다. 쿠폰 행 잠금은 수정·취소와 새 POS 적용을 직렬화한다. 이미 잡은 POS 적용의 후속 사용 기록은 취소 뒤에도 원 쿠폰에 보존한다.
- 수정 후 POS 잔여 한도는 이전 버전의 사용·예약을 포함한다. 집계 범위와 되돌림 기준은 [POS 플러그인 계약](../../contracts/pos-plugin/README.md#post-apipos-plugincouponsapplicable)을 따른다.
- 새 마이그레이션 `V202612042038`을 포함해 배포한다. 머지 전에는 독립 테스트 DB에서만 적용하며 공용 DB·실행 중 앱에는 먼저 적용하지 않는다.

## 쿠폰 사용 현황 · 성과 조회

모든 경로의 기준은 `/api/stores/{storeId}/coupons`다. `CouponPerformanceService`는 매장 소유권을 먼저 확인하고 쿠폰 · 사용 · 비교 수치를 한 REPEATABLE_READ 트랜잭션에서 조회한다. 연동별 수집 상태(`collection(s)`)는 그 트랜잭션이 끝난 뒤 연동마다 따로 조회한다 (#420). 집계 · 수집 신뢰 범위 · 비교 기간의 업무 기준은 [쿠폰 업무 규칙](domain.md#쿠폰)을 따른다.

| API | 요청 · 응답 |
|---|---|
| `GET /api/stores/{storeId}/coupons?from=&to=&status=&page=0&size=20` | `status`는 선택한 UPCOMING · RUNNING · ENDED다. `{storeId,from,to,today,asOf,coupons: Page<CouponPerformanceItem>,collections: CouponCollectionStatus[]}`. 운영 시작일 · 번호 내림차순. collections는 이 페이지 쿠폰들의 POS 연동별, 연동 번호 순 (빈 페이지면 빈 배열) |
| `GET /{couponId}/performance?from=&to=` | `{storeId,from,to,asOf,item,collection: CouponCollectionStatus,comparison}`. 같은 매장의 쿠폰만. collection은 그 쿠폰의 POS 연동 것 |
| `GET /{couponId}/redemptions?from=&to=&page=0&size=20` | `{storeId,couponId,from,to,asOf,source,complete,events: Page<CouponRedemptionRecord>}`. 발생 시각 · 번호 내림차순 |

- from · to는 양 끝 포함 최대 366일, 0001~9999년이다. page는 0 이상, size는 1~100이다.
- `CouponPerformanceItem`은 기존 `CouponResponse`, approvalId · integrationId · periodStatus · conditions · conditionsReadable · usage다. 조건이 객체 외 모양이면 conditions는 빈 객체, conditionsReadable은 false다.
- `usage`의 고정 상태는 `scope=RECORDED_EVENTS_ONLY`, `provenance=UNVERIFIED`, `complete=false`, `realPosVerified=false`다. status는 NO_RECORDS · RECORDED_ONLY · PARTIAL · INCONSISTENT이며 missingReasons는 문자열 배열이다.
- 사용 기록 수신 상태는 `collection(s)`로만 본다. `usage`에는 수신 상태 필드(옛 `collectionStatus`)와 `COLLECTION_NOT_CONNECTED` 사유를 두지 않는다 (#420). `collection`은 `IntegrationCouponCollectionService.status`의 결과 그대로이며 의미는 [사용 수집 상태 계약](domain.md#쿠폰)을 따른다. `usage.status=NO_RECORDS`이고 `collection.status=NOT_RECEIVED`면 미수신, 받은 사용이 전부 취소돼 `useCount=0`이면 실제 0건이다. collection은 연동별이라 같은 POS에서 다른 쿠폰만 쓰였으면 `usage.status=NO_RECORDS`인데 `collection.status=PARTIAL`이 된다. 이 조합도 사용 0건으로 확정하지 않는다 (사용 수치는 null).
- `usage`와 `collection`의 건수 · `lastReceivedAt`은 서로 다를 수 있다. `usage`는 이 쿠폰의 조회 기간 **사용(USE)** 과 그 사용을 되돌린 취소 · 환불을 기간 밖 것까지 세고(늦은 취소는 원 사용일에 반영), `lastReceivedAt`도 그 기록들 중 최대 수신 시각이다. `collection`은 **연동 전체**에서 조회 기간에 **발생한** 이벤트만 센다. 그래서 조회 기간 **뒤에 발생한** 취소 · 환불은 `usage`에만 들어가고, 같은 POS의 다른 쿠폰 사용은 `collection`에만 들어간다. 기간 안에 발생해 기간 뒤에 받은 취소는 조회 시점에 저장돼 있으면 둘 다에 들어가므로, 두 건수의 차이를 수신 지연으로 읽지 않는다. 화면은 사용 수치는 `usage`, 수신 여부 · 마지막 수신 시각은 `collection`에서 읽고 두 건수를 같은 값으로 맞춰 보이지 않는다.
- 수집 상태 조회가 실패하면 그 연동의 `collection(s)` 항목만 `status=UNAVAILABLE`, `missingReasons=[COLLECTION_STATUS_UNAVAILABLE]`이고 `provenance` · `lastReceivedAt` · `recordedPluginUses` · `otherRecordedEvents`는 null이다. 서버 로그에는 예외 · 원인 예외의 종류와 발생 위치만 남기고 원문 메시지는 남기지 않는다. 사용 · 성과 · 비교 수치와 응답 코드는 그대로다. 화면은 이를 미수신(`NOT_RECEIVED`)이나 0건으로 보이지 않는다. 조회 비용은 페이지 쿠폰들의 서로 다른 연동 수만큼이다.
- `usage` 수치 필드는 recordedUseEvents · recordedReversalEvents · useCount · discountAmount · appliedSales · issuedCount · usageRate · conversionRate다. 두 이벤트 수 외의 수치와 lastReceivedAt은 nullable이다. 복수 USE의 미확정 사유는 `MULTIPLE_USES_PER_ORDER_UNCONFIRMED`다.
- `comparison`은 basis · comparable · before · during · salesChange · orderChange · limitations다. basis는 `STORE_BUSINESS_DATE_EQUAL_CALENDAR_DAYS`다. before · during은 `{from,to,calendarDays,receivedDays,complete,inProgress,orderCount,salesAmount}`다. 응답 최상위 from · to와 비교 창의 from · to를 구분한다.
- limitations는 비교 조건을 나타내는 문자열 배열이다. 오늘 이후 제외는 `TODAY_AND_FUTURE_EXCLUDED`, 전·중 기간 간격은 `NON_ADJACENT_BASELINE`, 비교 운영일 없음은 `NO_OPERATING_DAYS_IN_RANGE`, 매출 미수신은 `SALES_NOT_FULLY_RECEIVED`다. 비교 창·증감 필드는 nullable이다.
- 집계 기록이 한 요청에 100,000건을 넘으면 기간/페이지 크기 축소를 요청하는 503을 준다.
- 오류는 조회 전용 `{code,message}`다. 기간/형식/페이지는 `400 COUPON_INVALID_REQUEST`, 남의 매장은 `403 FORBIDDEN`, 없는/다른 매장 쿠폰은 `404 COUPON_NOT_FOUND`, 일시 DB 장애는 `503 COUPON_UNAVAILABLE`, 집계 상한은 `503 COUPON_USAGE_RECORD_LIMIT`, 그 밖은 `500 COUPON_INTERNAL_ERROR`다. 오류 원문 · 원본 거래 · 인증 정보는 응답이나 로그에 넣지 않는다.

## 저장 입출금 출처

- 기존 `sales/cashflow` 응답은 `origin: { source, demoThrough }`를 추가한다. 출처 조회는 `IntegrationService.financialOrigin(storeId)` 계약을 사용하며 sales가 다른 도메인의 repository를 읽지 않는다. 업무 경계는 [금융 수신 계약과 데모 분리](domain.md#금융-수신-계약과-데모-분리)를 따른다.
- `DEMO`는 명시된 시연 저장 기록, `STORED_UNVERIFIED`는 출처 누락·혼합·실제 수집 미검증이다. 실제 금융 수집을 뜻하는 응답 코드는 제공하지 않는다. 금액·미수신 null·연동 상태·마지막 동기화 판단은 기존 API 계약을 유지한다.

## 매출 진단 · 주제별 운영 제안

- `POST/GET /api/stores/{storeId}/agent/sales-analysis`는 기존 기간에 선택적 `stage`·`actionTypes`·`diagnosisJobId`를 받는다. 생략은 기존 COMBINED다. DIAGNOSIS는 주제·기준 진단을 받지 않으며 ACTIONS는 PURCHASE·COUPON·MENU 중 하나 이상과 완료된 원인 진단 번호가 필수다.
- 매장 소유권을 먼저 확인한다. 기준 진단은 같은 요청자·매장·분석/비교 기간이며 SUCCEEDED·결과 저장된 DIAGNOSIS여야 한다. 다른 매장·기간·단계·미완료 진단으로 운영 제안을 만들거나 조회하지 않는다.
- 업무 키와 JSON 칸·검증은 [매출 분석 계약](../../contracts/sales-analysis/README.md#흐름)을 따른다. `request_params`에 검증된 단계·주제·기준 진단을 저장하며 SQL 칸을 추가하지 않는다. 내부 맥락의 `workflow`는 Spring이 작업 행과 원인 결과에서 채운다.
- 저장은 기존 내부 결과 API를 쓴다. 원인 단계는 원인 세 개 이하·제안 빈 배열, 운영 제안 단계는 원인 빈 배열·선택한 유형과 REVIEW만 허용한다. 기존 제안의 매장·유형 검증과 결과 한 번 저장·이전 결과 보존은 유지한다.

## 주간 매출 AI 분석

- `GET /api/stores/{storeId}/agent/sales-analysis/weekly`는 이번 회차 상태·저장 결과·알림을 조회한다. 주간 계산·시작·재시도 조건은 [매출 분석 업무 규칙](domain.md#매출-ai-원인-분석--운영-제안-247)을 따른다. 조회 요청으로 AI를 실행하지 않는다.
- 기존 settings GET·PUT은 disabledCategories와 mode(BALANCED·SALES_FOCUSED)를 다룬다. mode 생략은 기존 값을 유지하고 첫 저장은 BALANCED다. 배열·모드 형식 오류는 400, 다른 매장은 403이다.
- `AgentWeeklySalesAnalysisJob`은 전용 실행 스레드 안에서 ShedLock을 잡는다. `app.sales.weekly-analysis-job-enabled`는 로컬·테스트에서 false, dev에서 true다. AI 서비스가 설정되지 않았으면 작업을 만들지 않는다. 운영 환경 자동 실행은 기본값 false를 유지한다.
