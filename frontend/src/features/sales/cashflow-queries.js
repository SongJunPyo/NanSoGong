/** 회원·세션·매장·기간·페이지가 바뀌면 이전 자료를 다음 화면의 초기값으로 쓰지 않는다. */
export function cashflowQueryOptions(api, scope, range) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'cashflow', memberId, sessionEpoch, storeId, range.from, range.to],
    queryFn: ({ signal }) => api.getCashflow(storeId, range, { signal }),
    enabled: Boolean(memberId && storeId),
    retry: false,
  }
}

export function cashflowTransactionsQueryOptions(api, scope, date, page, enabled = true) {
  const { memberId, sessionEpoch, storeId } = scope
  return {
    queryKey: ['sales', 'cashflow-transactions', memberId, sessionEpoch, storeId, date, date, page],
    queryFn: ({ signal }) => api.getCashflowTransactions(storeId, { from: date, to: date }, { page, signal }),
    enabled: Boolean(enabled && memberId && storeId && date),
    retry: false,
  }
}
