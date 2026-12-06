"""카페 트렌드 키워드 찾기: Claude 웹 검색 → 코드 검사.

- 웹 검색은 기본형(web_search_20250305)을 쓴다. 검색 결과가 응답의 web_search_tool_result 블록으로 그대로 와서,
  LLM 이 적은 출처 주소가 이번에 실제로 검색된 주소인지 코드가 확인할 수 있다.
  (동적 필터링형 web_search_20260209 는 검색 결과를 코드 실행 안에서 걸러서, 응답에 주소가 다 남는다고 볼 수 없다)
- AI 답을 믿지 않는다 (docs/rules/ai.md 기본 원칙): 검색 결과에 없는 출처 주소 · AI 가 적은 날짜가 최근 2주 밖인 출처는 버리고,
  출처가 하나도 남지 않은 키워드는 버린다.
- 실패(거절 · 형식 오류 · 남은 키워드 0개 · 검색이 끝나지 않음)는 TrendKeywordsError.
  네트워크 · API 오류(anthropic.APIError)는 그대로 올린다. 부르는 쪽이 오류 응답으로 바꾼다.
- 키워드 · 출처 글은 로그에 남기지 않는다. 사용량(토큰 · 검색 횟수)과 개수만 남긴다.
- 안전 분류로 거절하면 서버가 다른 모델로 다시 답하게 한다 (server-side fallbacks). 실제로 답한 모델은 결과의 model 에 남는다.
"""

import json
import logging
import re
from collections import Counter
from datetime import date, timedelta
from typing import Any

import anthropic
from pydantic import ValidationError

from app.models.trend import TrendDraft, TrendKeyword, TrendKeywords, TrendSource
from app.prompts import render

logger = logging.getLogger(__name__)

MODEL = "claude-sonnet-5-5"                     # Opus 5.5 는 1회 약 0.8달러 (기본형 검색이라 입력이 많다). Sonnet 은 토큰 요금이 절반
MAX_KEYWORDS = 4
MAX_SEARCHES = 8                                # 웹 검색 한도 (1회 0.01달러)
MAX_SOURCES = 3                                 # 키워드 하나에 남길 근거 글 수
KEYWORD_MAX_LENGTH = 20
PERIOD_DAYS = 14                                # "최근 2주". 결과도 2주마다 새로 만든다 (Spring 이 보관 · 다시 부르기를 정한다)
MAX_TURNS = 3                                   # 검색이 길어져 응답이 멈추면(pause_turn) 이어 받는 최대 횟수
MAX_TOKENS = 16000
FALLBACK_BETA = "server-side-fallback-2026-07-01"
TOOLS = [{
    "type": "web_search_20250305", "name": "web_search", "max_uses": MAX_SEARCHES,
    "user_location": {"type": "approximate", "country": "KR"},
}]

_JSON_BLOCK = re.compile(r"```(?:json)?\s*(\{.*\})\s*```", re.S)
_WRITTEN_DAY = re.compile(r"(\d{4})\s*(?:[-./]|년)\s*(\d{1,2})\s*(?:[-./]|월)\s*(\d{1,2})(?!\d)")


class TrendKeywordsError(Exception):
    """출처가 확인된 키워드를 만들지 못했다. 다시 불러도 같은 결과일 수 있다 (재시도는 부르는 쪽이 정한다)."""


def period_start(base_date: date) -> date:
    """최근 2주의 첫날 (기준일 포함 14일)."""
    return base_date - timedelta(days=PERIOD_DAYS - 1)


def build_prompt(base_date: date) -> str:
    return render(
        "trend-keywords", today=base_date.isoformat(), since=period_start(base_date).isoformat(),
        max_keywords=str(MAX_KEYWORDS),
    )


def written_day(written: str | None) -> date | None:
    """AI 가 적은 글 날짜를 읽는다. 읽을 수 없으면 None (그 출처는 근거에서 뺀다).

    프롬프트는 YYYY-MM-DD 만 요구하지만 모델이 가끔 다르게 적는다. 앞부분이 연 · 월 · 일이면 읽고 뒤(시각 등)는 버린다:
    2026-12-01T09:00 · 2026.12.01 · 2026. 12. 1. · 2026/12/01 · 2026년 12월 1일. "11월 말" 처럼 연 · 일이 없는 것은 읽지 않는다.
    """
    found = _WRITTEN_DAY.match((written or "").strip())
    if not found:
        return None
    try:
        return date(*map(int, found.groups()))
    except ValueError:                          # 2026-12-32 같은 없는 날
        return None


def search_urls(content: list[Any]) -> set[str]:
    """응답에 들어 있는 웹 검색 결과 주소 전부. 검색 오류 블록(content 가 목록이 아닌 것)은 건너뛴다."""
    urls: set[str] = set()
    for block in content:
        if block.type == "web_search_tool_result" and isinstance(block.content, list):
            urls.update(r.url for r in block.content if r.type == "web_search_result")
    return urls


def parse_draft(text: str) -> TrendDraft:
    """LLM 답의 JSON 코드 블록을 읽는다. 코드 블록이 없으면 글 전체를 JSON 으로 본다."""
    found = _JSON_BLOCK.search(text)
    try:
        return TrendDraft.model_validate(json.loads(found.group(1) if found else text))
    except (json.JSONDecodeError, ValidationError) as exc:
        raise TrendKeywordsError("모델 답이 키워드 형식에 맞지 않습니다") from exc


def _plain(word: str) -> str:
    """중복 비교용: 띄어쓰기 · 영문 대소문자만 다른 키워드는 같은 키워드다."""
    return "".join(word.split()).casefold()


def check_sources(sources: list[TrendSource], urls: set[str], since: date, until: date, dropped: Counter[str]) -> list[TrendSource]:
    """검색 결과에 있고 날짜를 읽을 수 있고 기간 안인 출처만, 날짜를 YYYY-MM-DD 로 고쳐서 남긴다. 뺀 이유는 dropped 에 센다.

    AI 가 프롬프트의 기간 규칙을 어기고 오래된 글을 근거로 쓰는 일이 있어서 코드가 다시 본다 (Sonnet 실제 호출에서 확인).
    """
    kept: list[TrendSource] = []
    for source in sources:
        day = written_day(source.date)
        if source.url not in urls:
            dropped["검색 결과에 없는 주소"] += 1
        elif day is None:
            dropped["읽을 수 없는 날짜"] += 1
        elif not since <= day <= until:
            dropped["기간 밖 날짜"] += 1
        else:
            kept.append(source.model_copy(update={"date": day.isoformat()}))
    return kept


def check_keywords(draft: TrendDraft, urls: set[str], base_date: date) -> list[TrendKeyword]:
    """검색 결과에 있고 기간 안인 출처만 남기고, 출처 없는 · 빈 · 너무 긴 · 중복 키워드를 빼서 MAX_KEYWORDS 개까지."""
    since = period_start(base_date)
    kept: list[TrendKeyword] = []
    seen: set[str] = set()
    dropped: Counter[str] = Counter()
    for item in draft.keywords:
        word = item.keyword.strip()
        if not word or len(word) > KEYWORD_MAX_LENGTH or _plain(word) in seen:
            continue
        sources = check_sources(item.sources, urls, since, base_date, dropped)[:MAX_SOURCES]
        if not sources:
            continue
        seen.add(_plain(word))
        kept.append(item.model_copy(update={"keyword": word, "reason": item.reason.strip(), "sources": sources}))
        if len(kept) == MAX_KEYWORDS:
            break
    if dropped:
        logger.info("트렌드 출처를 뺀 이유: %s", dict(dropped))      # 날짜 형식 오류가 잦은지 본다 (글 내용은 남기지 않는다)
    return kept


class TrendFinder:
    """client 는 anthropic.Anthropic. 테스트에서는 정해진 응답을 돌려주는 가짜를 넣는다 (실제 호출 = 과금)."""

    def __init__(self, client: anthropic.Anthropic, model: str = MODEL):
        self._client = client
        self._model = model

    def find(self, base_date: date) -> TrendKeywords:
        messages: list[dict[str, Any]] = [{"role": "user", "content": build_prompt(base_date)}]
        content: list[Any] = []                 # 이어 받은 응답까지 모은 블록 (검색 결과 주소를 모으려고)
        input_tokens = output_tokens = searches = 0
        for _ in range(MAX_TURNS):
            response = self._client.beta.messages.create(
                model=self._model, max_tokens=MAX_TOKENS, messages=messages, tools=TOOLS,
                output_config={"effort": "medium"}, betas=[FALLBACK_BETA], fallbacks="default",
            )
            input_tokens += response.usage.input_tokens
            output_tokens += response.usage.output_tokens
            searches += getattr(getattr(response.usage, "server_tool_use", None), "web_search_requests", 0) or 0
            content.extend(response.content)
            if response.stop_reason != "pause_turn":
                break
            # 서버 검색이 길어져 멈췄다: 받은 답을 그대로 붙여 다시 보내면 이어서 한다 (사용자 말을 덧붙이지 않는다)
            messages = [*messages, {"role": "assistant", "content": response.content}]
        logger.info(
            "트렌드 키워드 호출: 모델 %s, 입력 %s · 출력 %s 토큰, 웹 검색 %s회, 끝난 이유 %s",
            response.model, input_tokens, output_tokens, searches, response.stop_reason,
        )
        if response.stop_reason == "pause_turn":
            raise TrendKeywordsError(f"검색이 {MAX_TURNS}번 이어 받아도 끝나지 않았습니다")
        if response.stop_reason == "refusal":
            raise TrendKeywordsError("모델이 답하지 않았습니다 (거절)")

        draft = parse_draft("".join(b.text for b in response.content if b.type == "text"))
        keywords = check_keywords(draft, search_urls(content), base_date)
        logger.info("트렌드 키워드: 모델이 낸 %s개 중 %s개 남김", len(draft.keywords), len(keywords))
        if not keywords:
            raise TrendKeywordsError("출처가 확인된 키워드가 없습니다")
        return TrendKeywords(base_date=base_date, model=response.model, keywords=keywords)
