import { CASHFLOW_PAGE_SIZE, cashflowRangeError } from '../utils/cashflow.js'

/** 입출금은 판매일 매출과 구분해 금융 거래일 기준의 서버 응답을 그대로 사용한다. */
export function createSalesApi(request) {
  const path = (storeId, range) => {
    if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
    const error = cashflowRangeError(range)
    if (error) throw new Error(error)
    return `/stores/${encodeURIComponent(storeId)}/sales/cashflow`
  }
  return {
    getCashflow: (storeId, range, { signal } = {}) => request(`${path(storeId, range)}?${new URLSearchParams({ from: range.from, to: range.to })}`, { signal }),
    getCashflowTransactions: (storeId, range, { page = 0, size = CASHFLOW_PAGE_SIZE, signal } = {}) => {
      const base = path(storeId, range)
      return request(`${base}/transactions?${new URLSearchParams({ from: range.from, to: range.to, page, size })}`, { signal })
    },
  }
}
