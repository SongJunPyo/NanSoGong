import { cashflowRangeError } from '../utils/cashflow.js'

const path = (storeId) => {
  if (!storeId) throw new Error('매장을 먼저 선택해 주세요.')
  return `/stores/${encodeURIComponent(storeId)}/sales/expenses`
}
const monthParts = (month) => {
  if (!/^(?!0000)\d{4}-(0[1-9]|1[0-2])$/.test(month ?? '')) throw new Error('확인할 월을 선택해 주세요.')
  return month.split('-').map(Number)
}

/** 비용 원본과 확인 상태만 보낸다. 기간 배분·예상 이익은 서버에서 계산한다. */
export function createExpenseApi(request) {
  return {
    getExpenses(storeId, { from, to, category = '', status = '', page = 0 }, { signal } = {}) {
      const error = cashflowRangeError({ from, to })
      if (error) throw new Error(error)
      const params = new URLSearchParams({ from, to, page, size: 20 })
      if (category) params.set('category', category)
      if (status) params.set('status', status)
      return request(`${path(storeId)}?${params}`, { signal })
    },
    getExpense: (storeId, expenseId, { signal } = {}) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}`, { signal }),
    createExpense(storeId, input, key) {
      if (!key) throw new Error('저장 요청 번호가 없어요. 다시 시도해 주세요.')
      return request(path(storeId), { method: 'POST', headers: { 'Idempotency-Key': key }, body: JSON.stringify(input) })
    },
    updateExpense: (storeId, expenseId, input) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}`, { method: 'PUT', body: JSON.stringify(input) }),
    changeExpenseStatus: (storeId, expenseId, status) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}/status`, { method: 'PATCH', body: JSON.stringify({ status }) }),
    getExpenseBankTransactions(storeId, { from, to, page = 0 }, { signal } = {}) {
      const error = cashflowRangeError({ from, to })
      if (error) throw new Error(error)
      return request(`${path(storeId)}/bank-transactions?${new URLSearchParams({ from, to, page, size: 20 })}`, { signal })
    },
    classifyExpenseBank: (storeId, bankId, category) => request(`${path(storeId)}/bank-transactions/${encodeURIComponent(bankId)}/category`, { method: 'PATCH', body: JSON.stringify({ category }) }),
    createExpenseFromBank(storeId, bankId, input, key) {
      if (!key) throw new Error('저장 요청 번호가 없어요. 다시 시도해 주세요.')
      return request(`${path(storeId)}/bank-transactions/${encodeURIComponent(bankId)}/expenses`, { method: 'POST', headers: { 'Idempotency-Key': key }, body: JSON.stringify(input) })
    },
    linkExpenseBank: (storeId, expenseId, bankTransactionId) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}/bank-transaction`, { method: 'PUT', body: JSON.stringify({ bankTransactionId }) }),
    getExpenseDuplicateCandidates: (storeId, expenseId, page = 0, { signal } = {}) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}/duplicate-candidates?${new URLSearchParams({ page, size: 20 })}`, { signal }),
    resolveExpenseDuplicate: (storeId, expenseId, input) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}/duplicate-resolutions`, { method: 'POST', body: JSON.stringify(input) }),
    replaceExpensePayroll: (storeId, expenseId, parts) => request(`${path(storeId)}/${encodeURIComponent(expenseId)}/payroll-replacements`, { method: 'PUT', body: JSON.stringify({ parts }) }),
    getExpenseConfirmations(storeId, month, { signal } = {}) {
      const [year, m] = monthParts(month)
      return request(`${path(storeId)}/confirmations?${new URLSearchParams({ year, month: m })}`, { signal })
    },
    confirmExpenseMonth(storeId, month, category, status) {
      const [year, m] = monthParts(month)
      return request(`${path(storeId)}/confirmations/${year}/${m}/${encodeURIComponent(category)}`, { method: 'PUT', body: JSON.stringify({ status }) })
    },
  }
}
