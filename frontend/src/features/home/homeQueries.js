/** 조건이 바뀌면 이전 매장·세션·페이지를 초기 자료로 쓰지 않는다. */
export function homeQueryOptions(api, scope, kind, params = {}) {
  const { memberId, sessionEpoch, storeId } = scope
  const method = { overview: 'getHomeOverview', briefing: 'getHomeBriefing', calendar: 'getHomeCalendar', store: 'getStore' }[kind]
  return {
    queryKey: ['home', kind, memberId, sessionEpoch, storeId, params],
    queryFn: ({ signal }) => api[method](storeId, { ...params, signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
    staleTime: 30_000,
  }
}

/** 첫 진입·새 조건은 자동 조회한다. 같은 조건의 캐시는 즉시 표시하고 5분간 재사용한다. */
export function homeCalendarQueryOptions(api, scope, params) {
  return {
    ...homeQueryOptions({ getHomeCalendar: api.getHomeCalendarMonth }, scope, 'calendar', params),
    staleTime: 5 * 60_000,
    gcTime: 30 * 60_000,
    refetchOnMount: true,
    refetchOnWindowFocus: false,
    refetchOnReconnect: false,
  }
}
export const homeLocalEventsKey = ({ memberId, sessionEpoch, storeId }) => ['home', 'local-events', memberId, sessionEpoch, storeId]

/** 이 회원 · 세션 · 매장의 브리핑 전부 (재고 · 미입고 쪽 번호와 관계없이). AI 분석이 끝나면 다시 읽는다 */
export const homeBriefingKey = ({ memberId, sessionEpoch, storeId }) => ['home', 'briefing', memberId, sessionEpoch, storeId]

/** 홈의 부족 요약은 혼합 상태 브리핑의 한 페이지가 아닌 서버 SHORTAGE 필터·전체 건수를 사용한다. */
export function homeShortagesQueryOptions(api, scope) {
  return {
    queryKey: ['home', 'shortages', scope.memberId, scope.sessionEpoch, scope.storeId],
    queryFn: ({ signal }) => api.getStockSummaries(scope.storeId, { active: true, statuses: ['SHORTAGE'], page: 0, size: 2 }, { signal }),
    enabled: Boolean(scope.memberId && scope.storeId),
    retry: false,
    staleTime: 30_000,
  }
}

/** 홈 AI 분석 작업 하나의 진행 (GET …/agent/jobs/{jobId}). 끝나거나 조회에 실패하면 더 묻지 않는다 */
export function homeAnalysisJobQueryOptions(api, scope, jobId, finished) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['home', 'analysis-job', memberId, sessionEpoch, storeId, jobId],
    queryFn: ({ signal }) => api.getHomeAnalysisJob(storeId, jobId, { signal }),
    enabled: Boolean(memberId && storeId && jobId),
    retry: false,
    refetchOnWindowFocus: false,
    refetchInterval: (query) => (query.state.status === 'error' || finished.includes(query.state.data?.status) ? false : 2000),
  }
}

/** 전체보기의 결정 대기 발주 · 쿠폰 · 메뉴 제안 한 쪽 */
export function homeSuggestionsQueryOptions(api, scope, page) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['home', 'suggestions', memberId, sessionEpoch, storeId, page],
    queryFn: ({ signal }) => api.getHomeSuggestions(storeId, { page, signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
    staleTime: 30_000,
  }
}

/**
 * 시작 API 응답(모양 = 브리핑 aiAnalysis.data, 계약 contracts/home-analysis)으로 브리핑의 AI 칸만 바꾼다.
 * 홈 진입마다 시작 응답 뒤에 브리핑 전체를 다시 읽지 않으려고 쓴다 (PR #431 리뷰). 브리핑이 없거나 응답이 비면 그대로 둔다
 */
export function withStartedAnalysis(briefing, started) {
  if (!briefing || !started) return briefing
  // 브리핑이 더 새 진행 중 작업을 갖고 있거나, 시작 응답의 작업이 끝난 것(같거나 더 새 결과 · 실패)을 이미 알면 덮지 않는다.
  // 작업 번호가 클수록 새 작업이다 (서버도 같은 기준으로 실패 · 결과를 고른다). PR #431 리뷰
  const current = briefing.aiAnalysis?.available ? briefing.aiAnalysis.data : null
  const startedJobId = started.runningJob?.jobId
  if (current && startedJobId && (current.runningJob?.jobId > startedJobId
    || (current.runningJob?.jobId !== startedJobId
      && [current.resultJobId, current.failedJob?.jobId].some((id) => id && id >= startedJobId)))) return briefing
  return { ...briefing, aiAnalysis: { ...briefing.aiAnalysis, available: true, data: started, error: null } }
}
