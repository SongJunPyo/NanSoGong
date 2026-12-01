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
