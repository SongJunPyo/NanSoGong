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
