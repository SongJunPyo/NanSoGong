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

/** 유형별 첫 제안을 읽어 다른 유형의 제안 수에 가려지지 않게 한다. */
export function homeSuggestionTypeQueryOptions(api, scope, type) {
  return {
    ...homeSuggestionsQueryOptions(api, scope, 0),
    queryKey: ['home', 'suggestion-type', scope.memberId, scope.sessionEpoch, scope.storeId, type],
    queryFn: ({ signal }) => api.getHomeSuggestions(scope.storeId, { types: [type], signal }),
  }
}
