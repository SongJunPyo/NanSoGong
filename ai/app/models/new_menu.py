"""신메뉴 추천 맥락 (#132 · #133, GET /internal/ai-jobs/{jobId}/menu-suggest-context).

예시 JSON: contracts/new-menu/context.response.json (Java · Python 계약 테스트가 같은 파일을 읽는다).
레시피 초안 맥락(RecipeContext)에 메뉴 분류 · 판매 상태, 판매 분석, 부족한 자료 코드가 더해진 모양이다.
- 모르는 값은 null 이다. 0 과 다르다 (판매 0 과 판매를 받지 못함을 구분한다)
- Java 가 더 주는 칸(menus.price · recipe)은 받지 않는다 (가격은 LLM 에 보내지 않는다)
- sales 는 근거(evidence.sales)로 그대로 다시 보낼 값이다 (보내는 단계는 아직 없다). 받은 숫자가 문자열로 바뀌지 않게 Decimal 을 쓰지 않는다
"""

from datetime import date

from pydantic import Field

from app.models.base import CamelModel
from app.models.recipe import ContextMenu, RecipeContext


class SuggestMenu(ContextMenu):
    category: str | None = None
    sale_status: str | None = None              # ON_SALE · SOLD_OUT · INACTIVE(판매 중지)
    deleted: bool = False


class SalesMenu(CamelModel):
    menu_id: int
    menu_name: str
    category: str | None = None
    quantity: int                               # 최근 28일 판매 수량
    change_rate: float | None = None            # 앞 28일 대비 증감률 %. 두 기간을 모두 받았을 때만 숫자


class SalesSummary(CamelModel):
    """어제까지 최근 28일(from ~ to)과 바로 앞 28일(previousFrom ~ previousTo)의 인기 · 부진 메뉴."""

    from_: date = Field(alias="from")           # from 은 Python 예약어라 칸 이름에 밑줄을 붙인다. JSON 이름은 from
    to: date
    previous_from: date
    previous_to: date
    received: bool                              # 최근 28일을 모두 받았는지
    previous_received: bool                     # 비교 28일을 모두 받았는지
    popular: list[SalesMenu] = []
    poor: list[SalesMenu] = []


class MenuSuggestContext(RecipeContext):
    menus: list[SuggestMenu] = []               # 모든 기본 메뉴. 판매 중지 · 삭제 메뉴도 온다 (같은 이름을 다시 추천하지 않게)
    sales: SalesSummary | None = None           # 받은 날이 하나도 없으면 null
    # 부족한 자료 코드: SALES_NOT_RECEIVED · SALES_PARTIAL · MISSING_UNIT_COST · STOCK_NOT_PROVIDED
    data_gaps: list[str] = []
