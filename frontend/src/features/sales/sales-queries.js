/** 매출 조회 캐시는 회원·세션·매장·조건별로 나눠 다른 매장 자료를 잠깐이라도 보여 주지 않는다. */
export function salesSummaryQueryOptions(api, scope, params) {
  const { memberId, sessionEpoch, storeId } = scope
  const { from, to, groupBy, compareFrom = null, compareTo = null } = params
  return {
    queryKey: ['sales', 'summary', memberId, sessionEpoch, storeId, from, to, groupBy, compareFrom, compareTo],
    queryFn: ({ signal }) => api.getSalesSummary(storeId, params, { signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
  }
}

export function salesCalendarQueryOptions(api, scope, month) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'calendar', memberId, sessionEpoch, storeId, month],
    queryFn: ({ signal }) => api.getSalesCalendar(storeId, month, { signal }),
    enabled: Boolean(memberId && storeId && month),
    retry: false,
  }
}

export function salesDayQueryOptions(api, scope, date) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'day', memberId, sessionEpoch, storeId, date],
    queryFn: ({ signal }) => api.getSalesDay(storeId, date, { signal }),
    enabled: Boolean(memberId && storeId && date),
    retry: false,
  }
}
