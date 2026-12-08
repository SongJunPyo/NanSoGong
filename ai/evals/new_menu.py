"""신메뉴 추천 품질 평가 (#472). 실제 Spring 의 레시피 검증 + 신메뉴 검사로 채점해 LangSmith Experiments 에 남긴다.

    cd ai
    SMOKE_LOGIN_ID=demo-campus SMOKE_PASSWORD=… python -m evals.new_menu      # 입력마다 3번 (실제 모델, 과금)

- 띄우는 방법 · 안전 장치 · 채점 · 다시 쓰기 원인 집계는 evals/live.py (실제 Spring 평가 공통 틀)
- 그래프는 레시피 초안과 같다 (app/graphs/recipe.py 신메뉴 모드). 결과 요약 · 실패 사유 함수는 evals/recipe.py 것을 쓴다.
  Spring 검증 뒤 Python 이 이름 중복 · 새 재료 개수 · 매장 재료 사용 · 고른 재료 · 메뉴 종류를 더 본다
- 입력 = 화면의 시작 요청 (조건 없음 · 사장님 조건 · 남은 재료 먼저(STOCK) · 요즘 뜨는 메뉴(TREND)). 재료는 demo-campus 데모 재료 이름으로
  적고 번호로 바꿔 보낸다. 모두 메뉴가 나와야 하는 정상 요청이다 (거절을 유도하는 조건은 #474)
- 매장 자료 부족(INSUFFICIENT_DATA) · 고른 재료 사용 중지(SELECTED_ITEM_UNAVAILABLE)는 모델 탓이 아니라 점수에서 뺀다
- TREND 의 트렌드 조회는 Spring 이 웹 검색을 부를 수 있다 (비용). 키워드는 화면 버튼 대신 고정 글로 넣는다
- pytest 는 tests/test_evals_new_menu.py. CI 는 이 파일을 돌리지 않는다
"""

import sys

from app.graphs.recipe import GRAPH_VERSION
from evals.live import LiveEval, by_name, evaluator, run_live_eval
from evals.recipe import codes_of, finished
from scripts.smoke import LocalDb, Spring, wait_until

DATASET_VERSION = 1                             # 1: 시작 요청 8개
DATASET = f"nansogong-new-menu-v{DATASET_VERSION}"

EXAMPLES = [
    {"name": "plain", "request": {}},
    {"name": "focus-winter-drink", "request": {"focus": "겨울에 어울리는 따뜻한 음료"}},
    {"name": "focus-kids-dessert", "request": {"focus": "아이들도 먹을 수 있는 디저트"}},
    {"name": "stock-drink-milk", "request": {"direction": "STOCK", "menuGroup": "DRINK", "ingredients": ["우유"]}},
    {"name": "stock-drink-beans-milk", "request": {"direction": "STOCK", "menuGroup": "DRINK", "ingredients": ["원두", "우유"]}},
    {"name": "stock-food-butter-egg", "request": {"direction": "STOCK", "menuGroup": "FOOD", "ingredients": ["버터", "계란"]}},
    {"name": "trend-drink-matcha", "request": {"direction": "TREND", "menuGroup": "DRINK", "keyword": "말차"}},
    {"name": "trend-food", "request": {"direction": "TREND", "menuGroup": "FOOD"}},
]


def start_body(request: dict, items: list[dict]) -> dict:
    """입력의 시작 요청 → Spring 시작 API 본문 (재료 이름 → 사용 중 원재료 번호)."""
    body = {key: value for key, value in request.items() if key != "ingredients"}
    if "ingredients" in request:
        body["itemIds"] = [by_name(items, name, "사용 중 원재료")["id"] for name in request["ingredients"]]
    return body


def make_target(spring: Spring, db: LocalDb, timeout: float, wait=wait_until):
    """입력 하나(시작 요청) → 신메뉴 추천 작업 → {result}."""
    items = [item for item in spring.store_get("/inventory-items", size=500)["content"]
             if item.get("active") and item.get("itemType") == "INGREDIENT"]

    def target(inputs: dict) -> dict:
        body = start_body(inputs["request"], items)
        return {"result": finished(spring, db, lambda: spring.store_post("/menus/new-menu-suggestions", body), timeout, wait)}

    return target


SPEC = LiveEval(
    title="신메뉴 추천",
    dataset=DATASET,
    examples=EXAMPLES,
    description="신메뉴 추천 평가 입력 (화면 시작 요청, demo-campus 재료 이름, #472)",
    experiment_prefix="new-menu",
    graph_version=GRAPH_VERSION,
    make_target=make_target,
    evaluators=[evaluator("result")],
    codes_of=codes_of,
)


if __name__ == "__main__":
    sys.exit(run_live_eval(SPEC))
