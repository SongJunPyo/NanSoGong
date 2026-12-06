"""카페 트렌드 키워드: 신메뉴 추천 화면에 버튼으로 보여 줄 요즘 이슈 키워드.

LLM 이 웹 검색으로 찾은 답(TrendDraft)을 코드가 검사해서 TrendKeywords 로 만든다 (app/trends/finder.py).
"""

from datetime import date

from pydantic import Field

from app.models.base import CamelModel


class TrendKeywordsRequest(CamelModel):
    """POST /trend-keywords 요청 (contracts/trend-keywords/request.json)."""

    base_date: date                             # 한국 날짜. Spring 이 정해서 보낸다 (최근 2주 = 이 날짜까지 14일)


class TrendSource(CamelModel):
    """키워드의 근거 글. url 은 이번 검색 결과에 실제로 있던 주소만 남는다 (코드가 확인)."""

    title: str
    url: str
    date: str | None = None                     # 글 날짜. LLM 이 적은 값을 코드가 읽어 YYYY-MM-DD 로 고친다 (못 읽으면 출처를 뺀다)


class TrendKeyword(CamelModel):
    keyword: str                                # 실제 글에 나온 짧은 메뉴 · 재료 · 맛 표현 (관련 줄임말 · 유행어 포함)
    reason: str = ""                            # 왜 이슈인지 한 문장
    sources: list[TrendSource] = []


class TrendDraft(CamelModel):
    """LLM 이 적는 JSON 모양. 받은 뒤 코드가 검사한다 (출처 확인 · 중복 · 길이 · 개수)."""

    keywords: list[TrendKeyword]


class TrendKeywords(CamelModel):
    """검사를 통과한 결과. 키워드는 1 ~ 4개이고, 모두 출처가 하나 이상 있다."""

    base_date: date                             # 기준 날짜 (최근 2주를 이 날짜까지로 본다)
    model: str                                  # 실제로 답한 모델 (거절 뒤 다른 모델로 넘어가면 그 모델)
    keywords: list[TrendKeyword] = Field(min_length=1, max_length=4)
