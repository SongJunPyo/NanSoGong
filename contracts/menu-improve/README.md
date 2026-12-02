# 메뉴 개선 추천 내부 API 계약 예시 (#185 · 결정 #122)

Python AI 워커 ↔ Spring 이 메뉴 개선 추천(`MENU_IMPROVE_SUGGEST`)에서 주고받는 JSON 예시입니다. Java(`MenuImproveContractTest`) · Python(`test_menu_improve_contracts.py`) 계약 테스트가 이 파일로 모양을 검증합니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다. 키 · 숫자 · `null` 규칙은 [레시피 초안 계약](../recipe-draft/README.md)과 같습니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `job.input.json` | Spring → Python `POST /jobs` 의 `input` (`ai_job.request_params`) | `Map` (`menuId`) |
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/menu-improve-context` 응답 | `MenuImproveContextResponse` |
| `suggestion.request.json` | 기존 `POST /internal/ai-jobs/{jobId}/suggestions` 요청 (메뉴 개선의 `payload` · `evidence` 모양) | `AgentSuggestionSaveRequest` |

## 무엇을 추천하나

- **원가 · 이익이 나빠진 메뉴**의 개선 방향이다. 판매량 부진은 다루지 않는다 (쿠폰 추천이 다룬다).
- 추천은 **개선 방향 글과 새 이름 제안(선택)** 까지다. 레시피 변경은 제안하지 않는다.
- 판매가 숫자는 AI 가 만들지 않는다. 화면이 보여 주는 참고 판매가는 Spring 이 계산한다 (지금 원가 ÷ 목표 원가율, 100원 단위).
- 추천만으로 메뉴 · 레시피 · 판매가를 바꾸지 않는다. 사장님이 메뉴 관리(UF-15)에서 직접 고친다. 승인 대기도 없다.

## 흐름

1. Spring 정기 작업(매일 05:00, #193)이 후보(`GET /api/stores/{storeId}/menus/improve-candidates` 와 같은 계산) 중 새로 추천할 메뉴를 골라 작업을 시작한다 (요청자 없음). 시험할 때는 `POST /api/stores/{storeId}/menus/{menuId}/improve-suggestions` 로 직접 시작할 수도 있다. 작업 종류 `MENU_IMPROVE_SUGGEST`, 업무 키 `menu-improve:menu:{menuId}` (메뉴마다 진행 중 작업 하나). 후보가 아닌 메뉴는 Spring 이 400 으로 막는다.
2. Python 이 `menu-improve-context` 로 대상 메뉴의 원가 · 이익을 읽는다.
3. 개선 방향 글과 새 이름(선택)을 만든다. 검증 · 수정 반복(레시피 초안)은 없다.
4. 기존 `suggestions` 로 `MENU` 제안 1개를 저장한다. **한 작업 = 제안 1개.**

## 작업 입력 `job.input.json`

- `menuId`: 대상 기본 메뉴 번호. 매장은 작업 행에서 정한다. 정기 작업은 요청자(사용자)가 없다.

## 맥락 `context.response.json`

- `baseDate` · `comparedDate`: 기준 날짜(한국)와 비교 시점(28일 전) 날짜.
- `target`: 대상 메뉴 판단. 금액은 모두 Spring 이 계산한 값이다.

  | 칸 | 뜻 |
  |---|---|
  | `costGroup` | 목표 원가율 그룹 `DRINK`(우유 없는 음료) · `MILK_DRINK`(우유 든 음료, 기본 레시피에 품목 분류 `유제품`) · `DESSERT`(푸드 카테고리). 카테고리를 등록하지 않은 메뉴는 `null` |
  | `price` · `cost` · `costRate` · `grossProfit` | 지금 판매가 · 원가(레시피 × 지금 단가) · 원가율 % · 1개당 이익 |
  | `targetCostRate` · `targetCostRateDefault` | 이 메뉴에 적용한 목표 원가율 %, 매장이 정하지 않아 서버 기본값(30)인지 |
  | `previousPrice` · `previousCost` · `previousGrossProfit` | 비교 시점의 판매가(가격 변경 기록) · 원가(그때 레시피 × 그때 단가) · 이익. 비교할 수 없으면(그때 단가 없음 · 그 뒤 만든 메뉴) 모두 `null` |
  | `profitChangeRate` | 1개당 이익 증감률 %. 비교 시점 이익이 0 이하거나 비교할 수 없으면 `null` |
  | `reasons` | `COST_RATE_OVER_TARGET`(원가율 > 목표) · `PROFIT_DROPPED`(이익 10% 이상 감소). 작업 시작 뒤 단가가 바뀌면 빈 목록일 수 있다 |

- `lines`: 지금 기본 레시피 재료별 사용량(관리 단위)과 지금 단가 · 비교 시점 단가 (모르면 `null`). 어느 재료 때문에 원가가 올랐는지 근거로 쓴다.
- `menuNames`: 이 매장의 모든 기본 메뉴 이름 (판매 중지 · 삭제 포함, 대상 메뉴 포함). 새 이름이 겹치지 않게 쓴다.
- 대상 메뉴의 원가를 계산할 수 없게 됐으면(레시피 · 단가가 지워짐) **409** 다. 추천할 근거가 없으니 작업을 `FAILED` 로 끝낸다.

## 제안 저장 `suggestion.request.json`

`suggestionType: MENU`, `workflowKey: menu-improve:menu:{menuId}`, 제목 `메뉴 개선 추천: <지금 메뉴 이름>`.
`summary` 는 AI 가 쓰지 않는다. Python 이 후보 이유(`target.reasons`)로 만든 한 줄이고, 이유가 없으면 `null` 이다.

**`payload`** (AI 가 만든 것)

| 키 | 뜻 |
|---|---|
| `menuId` | 작업 입력의 `menuId` 그대로 |
| `direction` | 개선 방향 글 (1 ~ 1000자). 맥락에 있는 사실(재료 단가 변화 · 원가율 · 이익 변화)만 근거로 쓰고, 판매가 금액은 쓰지 않는다 (화면이 참고 판매가를 따로 보여 준다). 사실과 제안(가설)을 구분해 쓴다 |
| `suggestedName` | 새 이름 제안. 이름을 바꿀 필요가 없으면 `null` |

**`evidence`** (Python 이 맥락 값을 그대로 옮긴다. AI 가 만들지 않는다)

| 키 | 뜻 |
|---|---|
| `baseDate` · `comparedDate` · `target` · `lines` | 맥락 응답 그대로 (추천 당시 근거) |

- Spring 은 저장할 때 다시 확인한다 (마지막 안전장치, 어기면 400): `menuId` 가 작업의 메뉴와 다름, `direction` 이 비었거나 1000자 초과, `suggestedName` 이 빈 글 · 100자 초과 · 지금 이름이나 다른 기본 메뉴(판매 중지 · 삭제 포함) 이름과 같음 (띄어쓰기 · 영문 대소문자 무시).
- 화면 상세는 원가 · 이익 · 참고 판매가를 **지금** 레시피 · 단가 · 목표 원가율로 다시 계산해서 보여 준다. `evidence` 는 추천 당시 값이다.
