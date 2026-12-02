# 레시피 초안 내부 API 계약 예시 (#35)

Python AI 워커 ↔ Spring 내부 API 가 주고받는 JSON 예시입니다. Java(`RecipeDraftContractTest`) · Python(`ai/tests/test_contracts.py`)이 **같은 파일**로 모양을 검증합니다.
칸 이름 · 모양을 바꿀 때는 이 파일을 먼저 고치고, 양쪽 테스트가 모두 통과해야 합니다.

| 파일 | API | Java 타입 |
|---|---|---|
| `context.response.json` | `GET /internal/ai-jobs/{jobId}/recipe-context` 응답 | `RecipeContextResponse` |
| `validate.request.json` | `POST /internal/ai-jobs/{jobId}/recipe-drafts/validate` 요청 (Python 이 실제로 보내는 모양) | `RecipeDraftValidateRequest` |
| `validate.valid.response.json` | 위 API 응답 — 통과 (새 재료 · 단가 없음 포함) | `RecipeDraftValidateResponse` |
| `validate.invalid.response.json` | 위 API 응답 — 실패 | `RecipeDraftValidateResponse` |

- 키는 camelCase 입니다. 값이 없을 수 있는 칸도 키는 항상 있고 값이 `null` 입니다.
- 금액 · 수량: Spring 은 숫자로 내보내고, Python 은 Decimal 을 **문자열**(`"200"`)로 보냅니다. 양쪽 모두 둘 다 받습니다.
- 초안 사용량 칸은 `quantity` 입니다 (Java 레시피 저장과 같은 이름). 검증 결과의 환산 사용량은 `normalizedQty` 입니다.
- 결과 `lines` 는 요청과 같은 순서 · 같은 개수입니다.
- `missingCosts` 는 단가가 확인되지 않은 **등록 품목 번호(itemId) 목록**입니다. 새 재료는 번호가 없어 넣지 않습니다.
- `reason` 코드: `ITEM_NOT_FOUND` · `ITEM_AMBIGUOUS` · `ITEM_INACTIVE` · `DUPLICATE_ITEM` · `UNKNOWN_UNIT` · `UNIT_MISMATCH` · `INVALID_QTY` · `NEW_ITEM`
  - `NEW_ITEM` 만 `ok: true` 와 함께 옵니다 (매장에 없는 새 재료. `valid` 를 막지 않고 `totalCost` 는 `null`).
  - `itemId` 를 줬는데 없으면 `ITEM_NOT_FOUND`, 이름이 사용 중지 품목과 같으면 `ITEM_INACTIVE` 입니다 (새 재료로 보지 않음).
- 요청의 `description` 은 검증에 쓰지 않아 Spring 이 무시합니다.

## 옵션 메뉴 초안 (#220)

옵션 메뉴(예: 샷 추가 · 오트밀크 변경)의 초안은 **기본 레시피 대비 증감량**이다. Spring 이 옵션 레시피를 저장하는 방식(음수 허용, 0 금지)과 같다. 작업 종류 `RECIPE_DRAFT` · 업무 키 `recipe-draft:menu:{menuId}`(옵션 메뉴 번호)는 기본 메뉴 초안과 같다.

| 파일 | API | 기본 메뉴와 다른 점 |
|---|---|---|
| `option.job.input.json` | Spring → Python `POST /jobs` 의 `input` | `baseMenuName`(옵션이 붙는 기본 메뉴 이름)이 있으면 옵션 모드다. 기본 메뉴 초안은 이 칸이 없다 |
| `option.context.response.json` | `recipe-context` 응답 | `baseMenu`: 기본 메뉴 번호 · 이름 · 지금 레시피(`appliesTo` 포함). 판매 중지된 기본 메뉴도 준다 (`menus` 에는 빠질 수 있어서). 옵션이 아니면 `null` |
| `option.validate.request.json` | `recipe-drafts/validate` 요청 | `quantity` 가 음수일 수 있다 (빼는 양) |
| `option.validate.*.response.json` | 위 API 응답 | 아래 코드 |

- 수량: 옵션 작업이면 0 이 아니면 통과다. 0 이면 `INVALID_QTY`.
- `OVER_DEDUCTED`: 기본 레시피와 더하면 음수가 되는 줄 (`ok: false`). 레시피 저장 때 하는 음수 검사와 같은 기준이다.
- 빼는 줄(음수)이 매장 품목이 아니면 `NEW_ITEM` 이 아니라 실패(`ITEM_NOT_FOUND`)다. 새 재료는 더하는 줄에만 쓴다.
- AI 는 `appliesTo: ALL` 줄만 만든다 (초안 줄에 `appliesTo` 칸이 없다).
- Python 이 Spring 검증 뒤 더 보는 것: 빼는 줄은 기본 레시피의 `ALL` 줄에 있는 품목이어야 한다 (주문 유형 전용 줄은 뺄 수 없다).
- 옵션 작업인데 맥락의 `baseMenu` 가 `null` 이면 Python 은 AI 를 부르지 않고 작업을 `FAILED`(`BASE_MENU_NOT_FOUND`)로 끝낸다. 안내 문구는 화면이 실패 코드로 정한다.
- 지금은 Python 모델 · 테스트만 이 예시를 읽는다. Spring 이 옵션 초안을 구현할 때 `RecipeDraftContractTest` 도 같은 파일을 읽게 해 주세요.
