"""테스트용 가짜 Spring · 가짜 LLM. 네트워크 · 과금 없이 그래프를 돌린다."""

from decimal import Decimal

from app.models.job import JobReport
from app.models.new_menu import FocusCheck, MenuSuggestContext, NewMenuDraft, TrendKeywords, TrendResult
from app.models.recipe import (
    ContextItem,
    ContextMenu,
    RecipeContext,
    RecipeDraft,
    RecipeLineCheck,
    RecipeLineDraft,
    RecipeValidation,
)
from app.models.suggestion import SavedSuggestion, SuggestionSave

CONTEXT = RecipeContext(
    items=[
        ContextItem(item_id=1, name="딸기청", unit="G", unit_cost=Decimal("12.5")),
        ContextItem(item_id=2, name="우유", unit="ML", unit_cost=Decimal("2.1")),
    ],
    menus=[ContextMenu(menu_id=10, name="카페라떼")],
)

GOOD_DRAFT = RecipeDraft(
    menu_name="딸기라떼",
    lines=[
        RecipeLineDraft(item_id=1, item_name="딸기청", quantity=Decimal("40"), unit="G"),
        RecipeLineDraft(item_id=2, item_name="우유", quantity=Decimal("200"), unit="ML"),
    ],
    description="딸기청과 우유로 만드는 기본 딸기라떼",
)

# 신메뉴 후보: 레시피 초안 + 분류 · 추천 이유 (분류 "커피" 는 CONTEXT 에 없어 정리 단계에서 비워진다)
NEW_MENU_DRAFT = NewMenuDraft(**GOOD_DRAFT.model_dump(), category="커피", reason="우유를 쓰는 메뉴가 잘 팔려요")

BAD_DRAFT = RecipeDraft(
    menu_name="딸기라떼",
    lines=[
        RecipeLineDraft(item_id=1, item_name="딸기청", quantity=Decimal("40"), unit="ML"),
        RecipeLineDraft(item_id=2, item_name="우유", quantity=Decimal("200"), unit="ML"),
    ],
)

VALID = RecipeValidation(
    valid=True,
    lines=[RecipeLineCheck(ok=True, item_id=1), RecipeLineCheck(ok=True, item_id=2)],
    total_cost=Decimal("920"),
)

INVALID = RecipeValidation(
    valid=False,
    lines=[RecipeLineCheck(ok=False, reason="UNIT_MISMATCH", item_id=1, unit="G"), RecipeLineCheck(ok=True)],
)


class FakeSpring:
    """validations 에 넣은 검증 결과를 차례로 돌려준다. 예외를 넣어 두면 그 차례에 예외를 던진다.

    받은 호출(검증 · 저장 · 보고)을 기록한다. report_errors 에 예외를 넣으면 보고를 받을 때 차례로 던진다.
    """

    def __init__(self, validations: list[RecipeValidation | BaseException], context: RecipeContext = CONTEXT):
        self._context = context
        self._validations = list(validations)
        self.context_calls: list[str] = []          # 어느 맥락 API 를 불렀는지
        self.validated: list[RecipeDraft] = []
        # 트렌드 조회에 돌려줄 답. 예외를 넣으면 조회할 때 던진다. 받은 검색어는 trend_requests 에 기록한다
        self.trends: TrendResult | Exception = TrendResult(available=False, reason="NOT_CONFIGURED")
        self.trend_requests: list[list[str]] = []
        self.saved: list[SuggestionSave] = []
        self.reports: list[tuple[int, JobReport]] = []
        self.report_errors: list[Exception] = []

    def get_recipe_context(self, job_id: int) -> RecipeContext:
        self.context_calls.append("recipe-context")
        return self._context

    def get_menu_suggest_context(self, job_id: int) -> MenuSuggestContext:
        # 레시피 맥락(RecipeContext)을 넣어도 신메뉴 맥락 모양으로 돌려준다 (더 오는 칸은 비어 있음)
        self.context_calls.append("menu-suggest-context")
        return MenuSuggestContext.model_validate(self._context.model_dump())

    def get_trends(self, job_id: int, keywords: list[str]) -> TrendResult:
        self.trend_requests.append(keywords)
        if isinstance(self.trends, Exception):
            raise self.trends
        return self.trends

    def validate_recipe(self, job_id: int, draft: RecipeDraft) -> RecipeValidation:
        self.validated.append(draft)
        result = self._validations.pop(0)
        if isinstance(result, BaseException):
            raise result
        return result

    def save_suggestion(self, job_id: int, suggestion: SuggestionSave) -> SavedSuggestion:
        self.saved.append(suggestion)
        return SavedSuggestion(suggestion_id=500, version=1)

    def report(self, job_id: int, report: JobReport) -> None:
        if self.report_errors:
            raise self.report_errors.pop(0)
        self.reports.append((job_id, report))


class FakeWriter:
    """drafts 에 넣은 초안을 차례로 돌려준다. 예외를 넣어 두면 그 차례에 예외를 던진다.

    받은 수정 요청(검증 결과) · 사장님 추천 방향(focus) · 기준 날짜(today)를 기록한다.
    신메뉴 검색어 고르기에는 keywords 를 돌려준다 (예외를 넣으면 던진다). 부른 횟수는 keyword_calls 에 센다.
    검색어 목록만 넣으면 사장님 조건 판단은 OK 로 돌려준다. 판단까지 정하려면 TrendKeywords 를 넣는다.
    """

    def __init__(
        self, drafts: list[RecipeDraft | Exception], keywords: list[str] | TrendKeywords | Exception | None = None
    ):
        self._drafts = list(drafts)
        keywords = ["뱅쇼", "유자차"] if keywords is None else keywords
        self._keywords = TrendKeywords(keywords=keywords, focus_check=FocusCheck.OK) if isinstance(keywords, list) else keywords
        self.keyword_calls = 0
        self.previouses: list[RecipeDraft | None] = []      # 수정 요청과 함께 받은 이전 초안
        self.feedbacks: list[RecipeValidation | None] = []
        self.focuses: list[str | None] = []
        self.todays: list = []
        self.trendses: list = []                            # 초안을 쓸 때 받은 트렌드 응답
        self.options: list[bool] = []                       # 옵션 메뉴 초안으로 불렀는지
        self.choices: list = []                             # 신메뉴: 초안을 쓸 때 받은 화면 조건 (NewMenuChoice, 레시피 모드는 None)
        self.keyword_menu_groups: list[str | None] = []     # 신메뉴: 검색어를 고를 때 받은 메뉴 종류
        self.picked_with_keywords: list[str | None] = []    # 신메뉴: 검색어를 고를 때 받은 사장님이 고른 키워드

    def write(
        self, menu_name, context, previous=None, validation=None, focus=None, today=None, trends=None, option=False, choice=None
    ) -> RecipeDraft:
        self.options.append(option)
        self.choices.append(choice)
        self.trendses.append(trends)
        self.previouses.append(previous)
        self.feedbacks.append(validation)
        self.focuses.append(focus)
        self.todays.append(today)
        next_draft = self._drafts.pop(0)
        if isinstance(next_draft, Exception):
            raise next_draft
        return next_draft

    def pick_keywords(self, context, focus, today, menu_group=None, keyword=None) -> TrendKeywords:
        self.keyword_calls += 1
        self.keyword_menu_groups.append(menu_group)
        self.picked_with_keywords.append(keyword)
        if isinstance(self._keywords, Exception):
            raise self._keywords
        return self._keywords
