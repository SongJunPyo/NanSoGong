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

/** 매출 AI 분석 주소. 비교 기간은 둘 다 넣거나 둘 다 뺀다 (서버 400 을 보내기 전에 막는다) */
const analysisPath = (storeId, { from, to, compareFrom, compareTo, stage }) => {
  if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
  checkRange({ from, to })
  if (Boolean(compareFrom) !== Boolean(compareTo)) throw new Error('비교 기간의 시작일과 종료일을 함께 정해 주세요.')
  if (compareFrom) checkRange({ from: compareFrom, to: compareTo }, '비교 기간: ')
  return `/stores/${encodeURIComponent(storeId)}/agent/sales-analysis${stage === 'DIAGNOSIS' || stage === 'ACTIONS' ? '/staged' : ''}`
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
    // AI 원인 분석 · 운영 제안 (#247 · #215). 운영 분석 작업을 시작하고, 같은 기간 · 비교 기간의 저장 결과를 읽는다
    startSalesAnalysis: (storeId, period) => request(analysisPath(storeId, period), {
      method: 'POST',
      body: JSON.stringify({ from: period.from, to: period.to, compareFrom: period.compareFrom ?? null, compareTo: period.compareTo ?? null,
        ...(period.stage ? { stage: period.stage } : {}),
        ...(period.stage === 'ACTIONS' ? { actionTypes: [...new Set(period.actionTypes ?? [])].sort(), diagnosisJobId: period.diagnosisJobId } : {}),
      }),
    }),
    getSalesAnalysis: (storeId, period, { signal } = {}) => {
      const path = analysisPath(storeId, period)
      const params = new URLSearchParams({ from: period.from, to: period.to })
      if (period.compareFrom) {
        params.set('compareFrom', period.compareFrom)
        params.set('compareTo', period.compareTo)
      }
      if (period.stage) params.set('stage', period.stage)
      if (period.stage === 'ACTIONS') {
        params.set('actionTypes', [...new Set(period.actionTypes ?? [])].sort().join(','))
        params.set('diagnosisJobId', String(period.diagnosisJobId))
      }
      return request(`${path}?${params}`, { signal })
    },
    getSalesAnalysisJob: (storeId, jobId, { signal } = {}) => {
      if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
      if (!jobId) throw new Error('조회할 분석 작업이 없어요.')
      return request(`/stores/${encodeURIComponent(storeId)}/agent/jobs/${encodeURIComponent(jobId)}`, { signal })
    },
    getCashflow: (storeId, range, { signal } = {}) => request(`${path(storeId, range)}?${new URLSearchParams({ from: range.from, to: range.to })}`, { signal }),
    getCashflowTransactions: (storeId, range, { page = 0, size = CASHFLOW_PAGE_SIZE, signal } = {}) => {
      const base = path(storeId, range)
      return request(`${base}/transactions?${new URLSearchParams({ from: range.from, to: range.to, page, size })}`, { signal })
    },
  }
}
