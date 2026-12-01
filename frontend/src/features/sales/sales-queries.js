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

/**
 * 재무 캘린더의 날짜별 운영 비용. 키를 'costs' 아래에 두어 비용을 고치면 원가율 · 예상 이익과 함께 다시 읽는다
 * (expenseMutationOptions 가 ['sales', 'costs', 회원, 세션, 매장] 을 갱신한다)
 */
export function salesCalendarExpensesQueryOptions(api, scope, month) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'costs', memberId, sessionEpoch, storeId, 'calendar', month],
    queryFn: ({ signal }) => api.getSalesCalendarExpenses(storeId, month, { signal }),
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

/** 원가율 · 비용 구성 (구현-5-4). 같은 기간의 예상 이익과 캐시를 나눈다 */
export function salesCostsQueryOptions(api, scope, range) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'costs', memberId, sessionEpoch, storeId, range.from, range.to],
    queryFn: ({ signal }) => api.getSalesCosts(storeId, range, { signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
  }
}

/** 저장된 수요예측의 현재 판매가 환산. 회원·세션·매장·기간별로 분리한다. */
export function salesForecastQueryOptions(api, scope, range) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'forecast', memberId, sessionEpoch, storeId, range.from, range.to],
    queryFn: ({ signal }) => api.getSalesForecast(storeId, range, { signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
  }
}

/** 예상 이익 (구현-5-5). 비용을 고친 뒤 다시 보면 서버가 새로 계산한다 */
export function salesProfitQueryOptions(api, scope, range) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'profit', memberId, sessionEpoch, storeId, range.from, range.to],
    queryFn: ({ signal }) => api.getSalesProfit(storeId, range, { signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
  }
}
