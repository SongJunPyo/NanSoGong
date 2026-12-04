import { financePreview } from './finance-mock.js'

/** 이전 화면 검토용 예시. 실제 계좌 API의 실패 대체값으로 쓰지 않는다. */
export async function getFinancePreview(days = 7) {
  if (![7, 30].includes(days)) throw new RangeError('예시 기간은 7일 또는 30일을 선택해 주세요.')
  return financePreview(days)
}

const id = (value) => {
  if (!/^[1-9]\d*$/.test(String(value))) throw new Error('조회할 매장 또는 계좌를 확인해 주세요.')
  return encodeURIComponent(value)
}

export function createFinanceApi(request) {
  const path = (storeId) => `/stores/${id(storeId)}/sales/bank-accounts`
  return {
    getFinanceFundsPlan(storeId, input, { signal } = {}) {
      if (![7, 30].includes(input.days)) throw new Error('자금을 살펴볼 기간을 선택해 주세요.')
      return request(`/stores/${id(storeId)}/sales/funds-plan`, { method: 'POST', body: JSON.stringify(input), signal })
    },
    getFinanceGuidance(storeId, { days = 7, purpose = 'OPERATING', prerequisite = 'UNKNOWN', signal } = {}) {
      if (![7, 30].includes(days) || !['OPERATING', 'INTERIOR', 'REFINANCE'].includes(purpose) || !['UNKNOWN', 'MET', 'NOT_MET'].includes(prerequisite)) throw new Error('금융 안내의 기간·용도·시연 조건을 확인해 주세요.')
      return request(`/stores/${id(storeId)}/sales/finance-guidance?${new URLSearchParams({ days, purpose, prerequisite })}`, { signal })
    },
    getFinanceAccounts(storeId, { page = 0, size = 20, signal } = {}) {
      if (!Number.isInteger(page) || page < 0 || !Number.isInteger(size) || size < 1 || size > 100) throw new Error('계좌 조회 페이지를 확인해 주세요.')
      return request(`${path(storeId)}?${new URLSearchParams({ page, size })}`, { signal })
    },
    setFinanceAccountIncluded(storeId, accountId, included) {
      if (typeof included !== 'boolean') throw new Error('집계 포함 여부를 확인해 주세요.')
      return request(`${path(storeId)}/${id(accountId)}`, { method: 'PATCH', body: JSON.stringify({ included }) })
    },
  }
}
