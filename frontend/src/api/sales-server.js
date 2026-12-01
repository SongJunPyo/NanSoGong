import { CASHFLOW_PAGE_SIZE, cashflowRangeError } from '../utils/cashflow.js'

export const SALES_GROUP_BYS = ['HOUR', 'DAY', 'WEEK', 'MONTH']

const storePath = (storeId) => {
  if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
  return `/stores/${encodeURIComponent(storeId)}/sales`
}

const checkRange = (range, what = '') => {
  const error = cashflowRangeError(range)
  if (error) throw new Error(`${what}${error}`)
}

const checkMonth = (month) => {
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(month ?? '')) throw new Error('올바른 달을 선택해 주세요.')
}

/**
 * 매출(POS 판매일 기준)과 입출금(금융 거래일 기준)은 따로 조회하고 합산하지 않는다.
 * 받지 못한 날의 null 은 서버 응답 그대로 둔다 (0원으로 바꾸지 않는다).
 */
export function createSalesApi(request) {
  const path = (storeId, range) => {
    const base = storePath(storeId)
    checkRange(range)
    return `${base}/cashflow`
  }
  return {
    getSalesSummary: (storeId, { from, to, groupBy = 'DAY', compareFrom, compareTo }, { signal } = {}) => {
      const base = storePath(storeId)
      checkRange({ from, to })
      if (!SALES_GROUP_BYS.includes(groupBy)) throw new Error('추이 단위를 다시 선택해 주세요.')
      const params = new URLSearchParams({ from, to, groupBy })
      if (compareFrom || compareTo) {
        checkRange({ from: compareFrom, to: compareTo }, '비교 기간: ')
        params.set('compareFrom', compareFrom)
        params.set('compareTo', compareTo)
      }
      return request(`${base}/summary?${params}`, { signal })
    },
    getSalesCalendar: (storeId, month, { signal } = {}) => {
      const base = storePath(storeId)
      checkMonth(month)
      return request(`${base}/calendar?${new URLSearchParams({ month })}`, { signal })
    },
    // 재무 캘린더의 날짜별 운영 비용 (구현-5-2). 비용 적용일 기준이라 출금일 · 매출과 합산하지 않는다
    getSalesCalendarExpenses: (storeId, month, { signal } = {}) => {
      const base = storePath(storeId)
      checkMonth(month)
      return request(`${base}/calendar/expenses?${new URLSearchParams({ month })}`, { signal })
    },
    getSalesDay: (storeId, date, { signal } = {}) => {
      const base = storePath(storeId)
      checkRange({ from: date, to: date })
      return request(`${base}/days/${encodeURIComponent(date)}`, { signal })
    },
    getSalesForecast: (storeId, { from, to }, { signal } = {}) => {
      const base = storePath(storeId)
      checkRange({ from, to })
      return request(`${base}/forecast?${new URLSearchParams({ from, to })}`, { signal })
    },
    // 원가율 · 비용 구성 (구현-5-4) · 예상 이익 (구현-5-5). 확인 불가 값(null)은 그대로 둔다
    getSalesCosts: (storeId, { from, to }, { signal } = {}) => {
      const base = storePath(storeId)
      checkRange({ from, to })
      return request(`${base}/costs?${new URLSearchParams({ from, to })}`, { signal })
    },
    getSalesProfit: (storeId, { from, to }, { signal } = {}) => {
      const base = storePath(storeId)
      checkRange({ from, to })
      return request(`${base}/profit?${new URLSearchParams({ from, to })}`, { signal })
    },
    getCashflow: (storeId, range, { signal } = {}) => request(`${path(storeId, range)}?${new URLSearchParams({ from: range.from, to: range.to })}`, { signal }),
    getCashflowTransactions: (storeId, range, { page = 0, size = CASHFLOW_PAGE_SIZE, signal } = {}) => {
      const base = path(storeId, range)
      return request(`${base}/transactions?${new URLSearchParams({ from: range.from, to: range.to, page, size })}`, { signal })
    },
  }
}
