import { EXPENSE_CATEGORIES, expenseAmountNeedsReview, expenseDraftError, toExpenseRequest } from './expenseModel.js'

export const BANK_COST_CATEGORIES = { ...EXPENSE_CATEGORIES, SUPPLIER_PAYMENT: '재료 구매 대금' }
export const bankCategoryLabel = (category) => BANK_COST_CATEGORIES[category] ?? ({ NEEDS_CHECK: '분류 확인 필요', SETTLEMENT: '정산' }[category] ?? '분류 확인 필요')

/** 금액 비교·합계는 원 단위 Number 연산 없이 소수 둘째 자리 정수로 계산한다. */
export function expenseMinorUnits(amount) {
  if (amount == null || expenseAmountNeedsReview(amount) || !/^\d{1,17}(\.\d{1,2})?$/.test(String(amount))) return null
  const [whole, fraction = ''] = String(amount).split('.')
  return BigInt(whole) * 100n + BigInt(fraction.padEnd(2, '0'))
}
export const minorUnitsText = (value) => `${value / 100n}.${String(value % 100n).padStart(2, '0')}`
export const sameExpenseAmount = (a, b) => expenseMinorUnits(a) != null && expenseMinorUnits(a) === expenseMinorUnits(b)

export function bankCostDraft(bank) {
  return { category: bank.category, periodStart: bank.date, periodEnd: bank.date, allocation: 'ON_DATE', memo: '' }
}
export function bankCostRequest(bank, draft) {
  if (bank.linkedExpenseId != null) throw new Error('이미 비용에 연결된 출금이에요. 연결된 비용을 확인해 주세요.')
  if (!EXPENSE_CATEGORIES[bank.category] || draft.category !== bank.category) throw new Error('운영 비용 분류를 먼저 저장해 주세요. 재료 구매 대금은 비용으로 등록하지 않아요.')
  if (expenseMinorUnits(bank.amount) == null) throw new Error('출금 원본 금액을 정확히 확인한 뒤 등록해 주세요.')
  // 금액은 검증용으로만 사용하고 요청에서 뺀다. 서버가 보관한 출금 원본으로 등록한다.
  const input = toExpenseRequest({ ...draft, amount: String(bank.amount) })
  return { category: input.category, periodStart: input.periodStart, periodEnd: input.periodEnd, allocation: input.allocation, memo: input.memo }
}
export const canLinkExpense = (bank, expense) => bank.linkedExpenseId == null && EXPENSE_CATEGORIES[bank.category]
  && expense.status === 'APPLIED' && !expense.duplicateOfExpenseId && !expense.replacesExpenseId
  && expense.bankTransactionId == null && expense.category === bank.category && sameExpenseAmount(bank.amount, expense.amount)

// 날짜·금액·분류에 따른 중복 후보 선정은 서버가 한다. 서로 다른 출금의 합치기만 화면에서도 막는다.
export const canMergeExpenses = (expense, target) => expense.status === 'DUPLICATE_CANDIDATE' && target.status === 'APPLIED'
  && String(expense.expenseId) !== String(target.expenseId)
  && (expense.bankTransactionId == null || target.bankTransactionId == null || String(expense.bankTransactionId) === String(target.bankTransactionId))
export const canSplitPayroll = (expense) => expense?.source === 'MANUAL' && expense.category === 'PAYROLL'
  && expense.status === 'APPLIED' && expense.bankTransactionId == null && !expense.duplicateOfExpenseId
export const canSelectPayrollBank = (bank) => bank.linkedExpenseId == null && bank.category === 'PAYROLL' && expenseMinorUnits(bank.amount) != null

export function payrollReplacementRequest(expense, selections) {
  if (!canSplitPayroll(expense)) throw new Error('출금에 연결하지 않은 반영 중 급여 합계만 나눌 수 있어요.')
  if (selections.length < 2 || selections.length > 100 || new Set(selections.map((p) => String(p.bankTransactionId))).size !== selections.length) throw new Error('서로 다른 출금을 2~100개 선택해 주세요.')
  if (selections.some((p) => !canSelectPayrollBank(p))) throw new Error('비용에 연결되지 않은 인건비 출금만 선택해 주세요.')
  const total = selections.reduce((sum, p) => sum + expenseMinorUnits(p.amount), 0n)
  if (expenseMinorUnits(expense.amount) == null || total !== expenseMinorUnits(expense.amount)) throw new Error('선택한 출금 합계가 기존 급여와 같아야 해요.')
  return selections.map((p) => {
    const memo = (p.memo ?? '').trim()
    if (memo.length > 255) throw new Error('메모는 255자까지 입력해 주세요.')
    return { bankTransactionId: p.bankTransactionId, memo: memo || null }
  })
}

export function bankDraftError(bank, draft) {
  if (expenseMinorUnits(bank.amount) == null) return '출금 원본 금액을 정확히 확인해 주세요.'
  return expenseDraftError({ ...draft, amount: String(bank.amount) })
}
