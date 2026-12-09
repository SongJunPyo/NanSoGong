import { EXPENSE_LABELS } from './fundsPlanModel.js'

// 계좌 잔액만 화면 목업이다 (실제 통장 잔액을 받는 API가 없다). 입출금 예정은 서버 자금 계획과 직접 추가한 일정으로 계산한다.
export const FINANCE_DEMO_ACCOUNTS = [
  { id: 'operating', bank: '우리은행', name: '매장 운영 통장', mask: '1002-***-4821', balance: 4320000 },
  { id: 'sales', bank: '신한은행', name: '매출 정산 통장', mask: '110-***-7290', balance: 2100000 },
]
// 실제 계좌 정보가 없어 정산 입금은 매출 정산 통장, 비용 출금은 매장 운영 통장에 담는다
const SETTLEMENT_ACCOUNT = 'sales'
const EXPENSE_ACCOUNT = 'operating'
// 자금 계획 조회 · 직접 추가 일정 · 캘린더 예정 표시가 모두 오늘부터 이 기간 안이다
export const FINANCE_PLAN_DAYS = 30

export function financeDemoAddDays(date, amount) {
  const next = new Date(`${date}T00:00:00Z`)
  next.setUTCDate(next.getUTCDate() + amount)
  return next.toISOString().slice(0, 10)
}

// 화면 일정은 원 단위 정수 · 이름 40자다 (수정 폼과 같은 기준). 서버 금액의 소수점은 반올림한다
const won = (amount) => Math.round(Number(amount))
const expenseName = (row) => {
  const category = EXPENSE_LABELS[row.category] ?? '지출'
  return (row.label ? `${category} · ${row.label}` : category).slice(0, 40)
}

/**
 * 자금 계획 응답(POST …/sales/funds-plan)을 화면 일정으로 바꾼다.
 * 정산 예정은 오늘 이후만, 비용은 사장님이 정한 결제일(paymentDate)이 있는 것만 넣는다. suggestedDate는 제안일이라 결제일로 쓰지 않는다 (domain.md 매장 자금 계획 3).
 * 결제일 미정 건수와 지난 미입금 정산(overdue)은 서버 값을 그대로 쓴다. 0원 일정은 합계에 영향이 없어 넣지 않는다.
 */
export function financePlanEntries(plan, today) {
  const settlements = plan.settlements.entries.filter((row) => row.date >= today && won(row.amount) > 0).map((row) => ({
    id: `settlement-${row.date}-${row.channel}`, date: row.date, name: (row.channel.endsWith('정산') ? row.channel : `${row.channel} 정산`).slice(0, 40),
    amount: won(row.amount), direction: 'IN', source: 'SETTLEMENT', accountId: SETTLEMENT_ACCOUNT,
  }))
  const expenses = plan.expenses.filter((row) => row.paymentDate && won(row.amount) > 0).map((row, index) => ({
    id: `expense-${row.expenseId ?? `planned-${index}`}`, date: row.paymentDate, name: expenseName(row),
    amount: won(row.amount), direction: 'OUT', source: 'EXPENSE', accountId: EXPENSE_ACCOUNT,
  }))
  const { overdueCount, overdueAmount } = plan.settlements
  return { entries: [...settlements, ...expenses], undated: plan.undatedExpenses, overdue: { count: overdueCount, amount: won(overdueAmount) } }
}

/** 서버 일정에 직접 추가 · 수정한 일정을 덮어쓰고 선택한 계좌의 일정만 남긴다. 원본 배열은 바꾸지 않는다 */
export function financeMergeEntries(entries, overrides, includedIds) {
  return [...entries.filter((entry) => !overrides[entry.id]), ...Object.values(overrides)]
    .filter((entry) => includedIds.includes(entry.accountId))
    .sort((a, b) => a.date.localeCompare(b.date) || a.direction.localeCompare(b.direction) || a.id.localeCompare(b.id))
}

/** 오늘부터 이번 주 일요일까지 */
export function financeWeekEntries(entries, today) {
  const weekday = new Date(`${today}T00:00:00Z`).getUTCDay()
  const through = financeDemoAddDays(today, (7 - weekday) % 7)
  return entries.filter((entry) => entry.date >= today && entry.date <= through)
}

export function financeDemoTotals(entries) {
  return entries.reduce((total, entry) => ({ ...total, [entry.direction]: total[entry.direction] + entry.amount }), { IN: 0, OUT: 0 })
}

export function financeDemoEntryLabel(entry) {
  return ({ SETTLEMENT: 'POS 결제 정산 예정', EXPENSE: '등록한 비용', MANUAL: entry.id.startsWith('manual-') ? '직접 추가한 일정' : '직접 수정한 일정' })[entry.source]
}

/** 목업 수정은 화면 메모리에만 적용한다. 날짜·금액을 조용히 보정하지 않는다. */
export function financeDemoSaveEntry(input, today, id) {
  const name = String(input.name ?? '').trim()
  const amountText = String(input.amount ?? '').replaceAll(',', '').trim()
  const amount = Number(amountText)
  if (!name || name.length > 40) throw new Error('일정 이름은 1~40자로 입력해 주세요.')
  if (!/^\d{4}-\d{2}-\d{2}$/.test(input.date) || Number.isNaN(Date.parse(`${input.date}T00:00:00Z`)) || new Date(`${input.date}T00:00:00Z`).toISOString().slice(0, 10) !== input.date || input.date < today || input.date > financeDemoAddDays(today, FINANCE_PLAN_DAYS - 1)) throw new Error('예정일은 오늘부터 30일 안에서 선택해 주세요.')
  if (!/^\d+$/.test(amountText) || !Number.isSafeInteger(amount) || amount < 1 || amount > 999999999) throw new Error('금액은 1원~999,999,999원 사이의 정수로 입력해 주세요.')
  if (!['IN', 'OUT'].includes(input.direction) || !FINANCE_DEMO_ACCOUNTS.some((account) => account.id === input.accountId)) throw new Error('입출금 구분과 계좌를 선택해 주세요.')
  return { id, name, amount, date: input.date, direction: input.direction, accountId: input.accountId, source: 'MANUAL' }
}


/** 예시 잔액에서 향후 30일 일정을 더하고 빼 일말 잔액을 낸다. 실제 금융 예측·상품 적합성 판단은 하지 않는다. */
export function financeDemoOutlook(today, balance, entries) {
  const through = financeDemoAddDays(today, FINANCE_PLAN_DAYS - 1)
  const upcoming = entries.filter((entry) => entry.date >= today && entry.date <= through)
  let projected = balance
  let lowest = balance
  let firstShortage = balance < 0 ? today : null
  for (let day = today; day <= through; day = financeDemoAddDays(day, 1)) {
    const totals = financeDemoTotals(upcoming.filter((entry) => entry.date === day))
    projected += totals.IN - totals.OUT
    lowest = Math.min(lowest, projected)
    if (projected < 0 && !firstShortage) firstShortage = day
  }
  return { lowest, firstShortage, next: upcoming.find((entry) => entry.direction === 'OUT'),
    benefitAmount: financeDemoTotals(upcoming.filter((entry) => entry.direction === 'OUT' && /원두|유제품|재료|전기|수도|인터넷|통신|공과금/.test(entry.name))).OUT }
}
