import { cashflowMonthCells } from '../../utils/cashflow.js'

// 화면 목업 전용이다. CODEF·마이데이터 응답이나 실제 매장 기록으로 저장하지 않는다.
export const FINANCE_DEMO_ACCOUNTS = [
  { id: 'operating', bank: '우리은행', name: '매장 운영 통장', mask: '1002-***-4821', balance: 4320000 },
  { id: 'sales', bank: '신한은행', name: '매출 정산 통장', mask: '110-***-7290', balance: 2100000 },
]

const EXPENSES = [
  { day: 5, name: '매장 월세', amount: 1200000, source: 'ESTIMATED' },
  { day: 10, name: '사업자 카드 대금', amount: 780000, source: 'BILL' },
  { day: 15, name: '직원 급여', amount: 2400000, source: 'ESTIMATED' },
  { day: 20, name: '전기·수도 요금', amount: 186000, source: 'BILL' },
  { day: 25, name: '원두·유제품 대금', amount: 520000, source: 'ESTIMATED' },
  { day: 28, name: '매장 인터넷 요금', amount: 38500, source: 'BILL' },
]

export function financeDemoAddDays(date, amount) {
  const next = new Date(`${date}T00:00:00Z`)
  next.setUTCDate(next.getUTCDate() + amount)
  return next.toISOString().slice(0, 10)
}

/** 날짜별 고정 예시다. 월 이동·새로고침으로 임의의 다른 금액을 만들지 않는다. */
export function financeDemoMonthEntries(month, overrides = {}) {
  const entries = []
  for (const date of cashflowMonthCells(month).filter(Boolean)) {
    const day = Number(date.slice(-2))
    const weekday = new Date(`${date}T00:00:00Z`).getUTCDay()
    if (weekday !== 0 && weekday !== 6) entries.push({
      id: `${date}-settlement`, date, name: '카드 매출 정산', direction: 'IN',
      amount: 420000 + (day * 17000 % 280000), source: 'SETTLEMENT', accountId: 'sales',
    })
    const expense = EXPENSES.find((row) => row.day === day)
    if (expense) entries.push({ id: `${month}-expense-${day}`, date, name: expense.name, amount: expense.amount, source: expense.source, direction: 'OUT', accountId: 'operating' })
  }
  return [...entries.filter((entry) => !overrides[entry.id]), ...Object.values(overrides).filter((entry) => entry.date.startsWith(`${month}-`))]
    .sort((a, b) => a.date.localeCompare(b.date) || a.direction.localeCompare(b.direction) || a.id.localeCompare(b.id))
}

export function financeDemoWeekEntries(today, overrides, includedIds) {
  const weekday = new Date(`${today}T00:00:00Z`).getUTCDay()
  const through = financeDemoAddDays(today, (7 - weekday) % 7)
  const months = [...new Set([today.slice(0, 7), through.slice(0, 7)])]
  return months.flatMap((month) => financeDemoMonthEntries(month, overrides))
    .filter((entry) => entry.date >= today && entry.date <= through && includedIds.includes(entry.accountId))
}

export function financeDemoTotals(entries) {
  return entries.reduce((total, entry) => ({ ...total, [entry.direction]: total[entry.direction] + entry.amount }), { IN: 0, OUT: 0 })
}

export function financeDemoEntryLabel(entry, today) {
  if (entry.date < today) return entry.direction === 'IN' ? '입금 내역 · 예시' : '출금 내역 · 예시'
  return ({ BILL: '청구 정보 · 예시', SETTLEMENT: '정산 예정 · 예시', ESTIMATED: '반복 거래로 추정', MANUAL: entry.id.startsWith('manual-') ? '직접 추가한 일정' : '직접 수정한 일정' })[entry.source]
}

/** 목업 수정은 화면 메모리에만 적용한다. 날짜·금액을 조용히 보정하지 않는다. */
export function financeDemoSaveEntry(input, today, id) {
  const name = String(input.name ?? '').trim()
  const amountText = String(input.amount ?? '').replaceAll(',', '').trim()
  const amount = Number(amountText)
  if (!name || name.length > 40) throw new Error('일정 이름은 1~40자로 입력해 주세요.')
  if (!/^\d{4}-\d{2}-\d{2}$/.test(input.date) || Number.isNaN(Date.parse(`${input.date}T00:00:00Z`)) || new Date(`${input.date}T00:00:00Z`).toISOString().slice(0, 10) !== input.date || input.date < today || input.date > financeDemoAddDays(today, 365)) throw new Error('예정일은 오늘부터 1년 이내로 선택해 주세요.')
  if (!/^\d+$/.test(amountText) || !Number.isSafeInteger(amount) || amount < 1 || amount > 999999999) throw new Error('금액은 1원~999,999,999원 사이의 정수로 입력해 주세요.')
  if (!['IN', 'OUT'].includes(input.direction) || !FINANCE_DEMO_ACCOUNTS.some((account) => account.id === input.accountId)) throw new Error('입출금 구분과 계좌를 선택해 주세요.')
  return { id, name, amount, date: input.date, direction: input.direction, accountId: input.accountId, source: 'MANUAL' }
}


/** 선택한 데모 계좌의 향후 30일 일말 잔액과 지출 안내다. 실제 금융 예측·상품 적합성 판단은 하지 않는다. */
export function financeDemoOutlook(today, balance, overrides, includedIds) {
  const through = financeDemoAddDays(today, 29)
  const entries = [...new Set([today.slice(0, 7), through.slice(0, 7)])]
    .flatMap((month) => financeDemoMonthEntries(month, overrides))
    .filter((entry) => entry.date >= today && entry.date <= through && includedIds.includes(entry.accountId))
  let projected = balance
  let lowest = balance
  let firstShortage = balance < 0 ? today : null
  for (let day = today; day <= through; day = financeDemoAddDays(day, 1)) {
    const totals = financeDemoTotals(entries.filter((entry) => entry.date === day))
    projected += totals.IN - totals.OUT
    lowest = Math.min(lowest, projected)
    if (projected < 0 && !firstShortage) firstShortage = day
  }
  return { lowest, firstShortage, next: entries.find((entry) => entry.direction === 'OUT'),
    benefitAmount: financeDemoTotals(entries.filter((entry) => entry.direction === 'OUT' && /원두|유제품|재료|전기|수도|인터넷|통신/.test(entry.name))).OUT }
}
