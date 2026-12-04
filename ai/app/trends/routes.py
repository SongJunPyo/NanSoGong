"""Spring → Python 카페 트렌드 키워드 API. 내부 토큰(X-Internal-Token)이 있어야 부를 수 있다.

    POST /trend-keywords    기준 날짜까지 최근 2주의 카페 메뉴 · 재료 키워드 1 ~ 4개와 출처를 돌려준다

Spring 이 2주에 한 번 부르고 결과를 보관한다 (docs/rules/ai.md 트렌드 키워드).
작업 API(/jobs)와 달리 바로 답한다. 웹 검색 때문에 몇 분 걸릴 수 있다 (최악 약 9분, 계약 README).
모양 · 예시 · 오류 코드: contracts/trend-keywords/
"""

import logging
from typing import Annotated

import anthropic
from fastapi import APIRouter, Depends, Request

from app.errors import AppError
from app.models.trend import TrendKeywords, TrendKeywordsRequest
from app.security import require_internal_token
from app.trends.finder import TrendFinder, TrendKeywordsError

logger = logging.getLogger(__name__)

router = APIRouter(prefix="/trend-keywords", tags=["트렌드 키워드"], dependencies=[Depends(require_internal_token)])

# Claude 호출 하나의 대기 한도. SDK 자동 재시도는 끈다 (기본값: 10분 · 2번 재시도 → 최악 30분이 넘는다)
# 이어 받기 최대 3번(finder.MAX_TURNS) × 3분 = 최악 약 9분. Spring 은 10분까지 기다린다 (계약)
CALL_TIMEOUT_SECONDS = 180.0


def make_finder(api_key: str) -> TrendFinder | None:
    """서버가 뜰 때(main.py lifespan) 한 번 부른다. 키가 없으면 None 이고 /trend-keywords 만 503 이다."""
    if not api_key:
        return None
    return TrendFinder(anthropic.Anthropic(api_key=api_key, timeout=CALL_TIMEOUT_SECONDS, max_retries=0))


def get_finder(request: Request) -> TrendFinder:
    finder = getattr(request.app.state, "trend_finder", None)
    if finder is None:
        raise AppError(503, "TREND_NOT_READY", "AI 서비스에 Claude 키가 설정되지 않았습니다")
    return finder


@router.post("", response_model=TrendKeywords)
def trend_keywords(body: TrendKeywordsRequest, finder: Annotated[TrendFinder, Depends(get_finder)]) -> TrendKeywords:
    # 실패 원인은 Spring 이 다르게 할 일이 없어서(다음에 다시 부른다) 코드 하나로 묶는다. 원인은 로그에 남긴다
    try:
        return finder.find(body.base_date)
    except TrendKeywordsError as exc:
        logger.warning("트렌드 키워드 실패 (기준일 %s): %s", body.base_date, exc)
    except anthropic.APIError as exc:
        # 연결 실패 · 시간 초과 · 429 · 5xx · 키 오류. 오류 본문에는 요청 내용이 섞일 수 있어 종류만 남긴다
        logger.warning("트렌드 키워드 실패 (기준일 %s): Claude 호출 오류 %s", body.base_date, type(exc).__name__)
    raise AppError(502, "TREND_KEYWORDS_FAILED", "트렌드 키워드를 만들지 못했습니다")
