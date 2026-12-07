"""카페 트렌드 키워드 찾기 (app/trends/finder.py). 실제 Claude 는 부르지 않는다 (가짜 client)."""

import json
from datetime import date
from types import SimpleNamespace

import pytest

from app.trends.finder import (
    FALLBACK_BETA,
    MAX_SEARCHES,
    MAX_TURNS,
    MODEL,
    TrendFinder,
    TrendKeywordsError,
    build_prompt,
)

BASE_DATE = date(2026, 12, 4)
A, B, C, D = (f"https://news.example/{n}" for n in "abcd")


def search_block(*urls: str):
    results = [SimpleNamespace(type="web_search_result", url=u, title="기사") for u in urls]
    return SimpleNamespace(type="web_search_tool_result", content=results)


def text_block(keywords: list[dict], fenced: bool = True):
    body = json.dumps({"keywords": keywords}, ensure_ascii=False)
    return SimpleNamespace(type="text", text=f"```json\n{body}\n```" if fenced else body)


def keyword(word: str, *urls: str, reason: str = "여러 카페가 냈다", written: str | None = "2026-12-01") -> dict:
    return {"keyword": word, "reason": reason, "sources": [{"title": "기사", "date": written, "url": u} for u in urls]}


def response(*blocks, stop_reason: str = "end_turn", model: str = MODEL, searches: int = 1):
    usage = SimpleNamespace(input_tokens=1000, output_tokens=100, server_tool_use=SimpleNamespace(web_search_requests=searches))
    return SimpleNamespace(content=list(blocks), stop_reason=stop_reason, model=model, usage=usage)


class FakeClient:
    """beta.messages.create 가 받은 값을 기록하고, 넣어 둔 응답을 차례로 돌려준다."""

    def __init__(self, *responses):
        self._responses = list(responses)
        self.calls: list[dict] = []
        self.beta = SimpleNamespace(messages=SimpleNamespace(create=self._create))

    def _create(self, **kwargs):
        self.calls.append({**kwargs, "messages": list(kwargs["messages"])})
        return self._responses.pop(0)


def find(*responses):
    client = FakeClient(*responses)
    return TrendFinder(client).find(BASE_DATE), client


def test_keywords_keep_only_sources_found_by_the_search():
    result, client = find(response(search_block(A, B), text_block([
        keyword("딸기", A, C),                  # C 는 검색 결과에 없다 → 출처에서 빠진다
        keyword("밤", B),
        keyword("붕어빵", C),                   # 출처가 하나도 확인되지 않는다 → 키워드가 빠진다
    ])))

    assert [k.keyword for k in result.keywords] == ["딸기", "밤"]
    assert [s.url for s in result.keywords[0].sources] == [A]
    assert result.base_date == BASE_DATE and result.model == MODEL
    call = client.calls[0]
    assert call["model"] == MODEL and call["tools"][0]["type"] == "web_search_20250305"
    assert call["tools"][0]["max_uses"] == MAX_SEARCHES
    assert call["betas"] == [FALLBACK_BETA] and call["fallbacks"] == "default"   # 거절되면 서버가 다른 모델로 답한다


def test_duplicate_long_or_blank_keywords_are_dropped_and_only_four_are_kept():
    words = ["딸기", " 딸 기 ", "가" * 21, "  ", "밤", "뱅쇼", "밀크티", "초콜릿"]
    result, _ = find(response(search_block(A), text_block([keyword(w, A) for w in words])))

    assert [k.keyword for k in result.keywords] == ["딸기", "밤", "뱅쇼", "밀크티"]


def test_sources_written_outside_the_two_weeks_are_dropped():
    # 기준일 12-04 → 기간 11-21 ~ 12-04. Sonnet 실제 호출에서 11-11 · 11-17 글을 근거로 쓴 일이 있었다
    answer = {"keywords": [
        {"keyword": "딸기", "reason": "", "sources": [
            {"title": "오래된 글", "url": A, "date": "2026-11-11"},
            {"title": "기간 첫날", "url": B, "date": "2026-11-21"},
            {"title": "앞날", "url": C, "date": "2026-12-05"},
            {"title": "날짜 모름", "url": D, "date": None},
        ]},
        keyword("흑임자", A, written="2026-11-17"),             # 출처가 모두 기간 밖 → 키워드가 빠진다
        keyword("뱅쇼", A, written="11월 말"),                   # 날짜를 확인할 수 없다 → 키워드가 빠진다
    ]}
    text = SimpleNamespace(type="text", text=json.dumps(answer, ensure_ascii=False))

    result, _ = find(response(search_block(A, B, C, D), text))

    assert [k.keyword for k in result.keywords] == ["딸기"]
    assert [s.url for s in result.keywords[0].sources] == [B]


@pytest.mark.parametrize("written", [None, "", "11월 말", "12월 1일", "2026-12-32", "2026-11"])
def test_sources_without_a_readable_date_are_dropped(written):
    with pytest.raises(TrendKeywordsError, match="출처가 확인된"):
        find(response(search_block(A), text_block([keyword("딸기", A, written=written)])))


@pytest.mark.parametrize("written", ["2026-12-01", "2026-12-01T09:00", "2026.12.01", "2026. 12. 1.", "2026/12/01", "2026년 12월 1일"])
def test_common_date_forms_are_read_and_saved_as_iso(written):
    result, _ = find(response(search_block(A), text_block([keyword("딸기", A, written=written)])))

    assert result.keywords[0].sources[0].date == "2026-12-01"        # Spring · 화면은 늘 YYYY-MM-DD 를 받는다


def test_sources_are_cut_to_three():
    result, _ = find(response(search_block(A, B, C, D), text_block([keyword("딸기", A, B, C, D)])))

    assert [s.url for s in result.keywords[0].sources] == [A, B, C]


def test_answer_without_code_block_is_read_as_json():
    result, _ = find(response(search_block(A), text_block([keyword("딸기", A)], fenced=False)))

    assert result.keywords[0].keyword == "딸기"


def test_paused_search_is_continued_and_its_results_count():
    first = response(search_block(A), stop_reason="pause_turn")
    second = response(search_block(B), text_block([keyword("딸기", A), keyword("밤", B)]))

    result, client = find(first, second)

    assert [k.keyword for k in result.keywords] == ["딸기", "밤"]     # 앞 응답의 검색 결과(A)도 출처로 인정
    assert len(client.calls) == 2
    resent = client.calls[1]["messages"]
    assert resent[-1] == {"role": "assistant", "content": first.content}   # 사용자 말을 덧붙이지 않고 이어 받는다


def test_search_that_never_finishes_fails():
    with pytest.raises(TrendKeywordsError, match="끝나지 않았습니다"):
        find(*[response(search_block(A), stop_reason="pause_turn") for _ in range(MAX_TURNS)])


@pytest.mark.parametrize(
    ("answer", "message"),
    [
        (response(stop_reason="refusal"), "거절"),
        (response(search_block(A), SimpleNamespace(type="text", text="키워드를 찾지 못했어요")), "형식"),
        (response(search_block(A), text_block([{"reason": "이름이 없다"}])), "형식"),
        (response(search_block(A), text_block([keyword("딸기", B)])), "출처가 확인된"),
        (response(text_block([])), "출처가 확인된"),
    ],
)
def test_unusable_answers_fail(answer, message):
    with pytest.raises(TrendKeywordsError, match=message):
        find(answer)


def test_search_error_block_gives_no_urls():
    error = SimpleNamespace(type="web_search_tool_result", content=SimpleNamespace(error_code="max_uses_exceeded"))

    with pytest.raises(TrendKeywordsError, match="출처가 확인된"):
        find(response(error, text_block([keyword("딸기", A)])))


def test_prompt_has_the_two_week_period_and_count():
    prompt = build_prompt(BASE_DATE)

    assert "오늘은 2026-12-04 입니다." in prompt
    assert "최근 2주(2026-11-21 ~ 2026-12-04)" in prompt
    assert "키워드 4개" in prompt and "$" not in prompt
