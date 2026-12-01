import { formatCashflowAmount, todayDateKey } from '../../utils/format.js'

export const EXPENSE_CATEGORIES = { RENT: '임대료', PAYROLL: '인건비', FEE: '수수료', UTILITY: '공과금', OTHER: '기타' }
export const EXPENSE_STATUSES = { APPLIED: '계산에 반영', EXCLUDED: '계산에서 제외', DUPLICATE_CANDIDATE: '중복 확인 대기' }
export const EXPENSE_CONFIRMATIONS = { UNCONFIRMED: '미확인', CONFIRMED: '입력 확인', NOT_APPLICABLE: '해당 없음' }
export const EXPENSE_ALLOCATIONS = { EVEN: '적용 기간에 나누어 반영', ON_DATE: '발생일 하루에 반영' }

// JSON 숫자의 간격이 0.01원보다 커지는 범위는 원본 소수를 복원할 수 없다.
export const expenseAmountNeedsReview = (amount) => typeof amount === 'number' && Math.abs(amount) >= 2 ** 46
export const formatExpenseAmount = (amount) => expenseAmountNeedsReview(amount) ? '원본 금액 확인 필요' : formatCashflowAmount(amount)

export function expenseDraft(expense, category = 'UTILITY') {
  const today = todayDateKey()
  return {
    category: expense?.category ?? (EXPENSE_CATEGORIES[category] ? category : 'UTILITY'),
    amount: expense?.amount == null || expenseAmountNeedsReview(expense.amount) ? '' : String(expense.amount),
    periodStart: expense?.periodStart ?? `${today.slice(0, 7)}-01`,
    periodEnd: expense?.periodEnd ?? today,
    allocation: expense?.allocation ?? 'EVEN', memo: expense?.memo ?? '',
  }
}

const validDate = (date) => /^(?!0000)\d{4}-\d{2}-\d{2}$/.test(date ?? '') && Number.isFinite(Date.parse(date)) && new Date(date).toISOString().slice(0, 10) === date
const amountText = (amount) => String(amount).replaceAll(',', '').trim()

export function expenseDraftError(draft) {
  if (!EXPENSE_CATEGORIES[draft.category]) return '비용 항목을 선택해 주세요.'
  // 소수 금액을 Number로 바꾸지 않는다. DECIMAL(19,2)의 원본을 문자열로 전송한다.
  const amount = amountText(draft.amount)
  if (!/^\d+(\.\d{1,2})?$/.test(amount)) return '금액은 0 이상, 소수 둘째 자리까지 입력해 주세요.'
  if (amount.split('.')[0].replace(/^0+(?=\d)/, '').length > 17) return '금액은 정수 17자리까지 입력할 수 있어요.'
  if (!validDate(draft.periodStart) || !validDate(draft.periodEnd)) return '적용 시작일과 종료일을 올바르게 선택해 주세요.'
  if (draft.periodStart > draft.periodEnd) return '적용 종료일은 시작일보다 빠를 수 없어요.'
  if (!EXPENSE_ALLOCATIONS[draft.allocation]) return '비용 반영 방식을 선택해 주세요.'
  if (draft.allocation === 'ON_DATE' && draft.periodStart !== draft.periodEnd) return '하루 반영은 시작일과 종료일이 같아야 해요.'
  if (draft.memo.length > 255) return '메모는 255자까지 입력해 주세요.'
  return ''
}

export function toExpenseRequest(draft) {
  const error = expenseDraftError(draft)
  if (error) throw new Error(error)
  return { category: draft.category, amount: amountText(draft.amount).replace(/^0+(?=\d)/, ''), periodStart: draft.periodStart,
    periodEnd: draft.periodEnd, allocation: draft.allocation, memo: draft.memo.trim() || null }
}

export function expenseSaveMessage(expense) {
  if (expense.status === 'DUPLICATE_CANDIDATE') return '중복 확인 대기로 저장했어요. 아직 예상 이익 계산에는 반영되지 않았어요.'
  if (expense.status === 'EXCLUDED') return '저장했어요. 이 비용은 계산에서 제외돼 있어요.'
  return '저장했어요. 해당 기간의 비용과 예상 이익에 반영돼요.'
}

export function expenseManageUrl(expense) {
  const from = `${expense.periodStart.slice(0, 7)}-01`
  const end = new Date(`${from}T00:00:00Z`)
  end.setUTCMonth(end.getUTCMonth() + 1); end.setUTCDate(0)
  return `/sales/costs/manage?${new URLSearchParams({ from, to: end.toISOString().slice(0, 10) })}`
}
