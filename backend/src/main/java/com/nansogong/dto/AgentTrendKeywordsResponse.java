package com.nansogong.dto;

import java.time.LocalDate;
import java.util.List;

/**
 * 카페 트렌드 키워드 (#441). 신메뉴 추천 화면의 키워드 버튼(#442)이 읽는다. 전국 공통이라 모든 매장이 같은 값을 본다.
 * Python POST /trend-keywords 응답(contracts/trend-keywords/response.json)에서 화면에 필요한 칸만 준다 (model 은 주지 않는다).
 *
 * @param baseDate 만든 기준일 (한국 날짜). 보관된 결과가 없으면 null
 * @param keywords 1 ~ 4개. 보관된 결과가 없으면 빈 배열 (화면은 버튼을 숨긴다)
 */
public record AgentTrendKeywordsResponse(LocalDate baseDate, List<Keyword> keywords) {

    public static AgentTrendKeywordsResponse empty() {
        return new AgentTrendKeywordsResponse(null, List.of());
    }

    /** reason 은 AI 가 쓴 한 문장, sources 는 근거 글 1 ~ 3개 */
    public record Keyword(String keyword, String reason, List<Source> sources) {}

    /** date 는 AI 가 적은 글 날짜를 형식 검사 없이 글자 그대로 (예: "2026-12-01"), 모르면 null. 형식이 달라도 결과 전체를 버리지 않으려고 문자열로 받는다 */
    public record Source(String title, String url, String date) {}
}
