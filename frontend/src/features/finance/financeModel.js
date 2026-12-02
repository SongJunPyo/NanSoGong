import { won } from '../../lib/format.js'
import { formatCalendarDate, formatCashflowAmount } from '../../utils/format.js'

export const FINANCE_PERIODS = [{ value: 7, label: '7일' }, { value: 30, label: '30일' }]

/** 고정 예시를 오늘 기준으로 오해하지 않도록 연도를 포함한다. */
export function formatFinanceDate(date) {
  return `${date.slice(0, 4)}년 ${formatCalendarDate(date)}`
}

/** 그래프의 양끝 밖을 가리켜도 가장 가까운 날짜 안에서 고른다. */
export function financePointIndex(position, count) {
  if (count < 1) return null
  if (!Number.isFinite(position)) return 0
  return Math.max(0, Math.min(count - 1, Math.round(position * (count - 1))))
}

/** 목업 안 숫자끼리 일치시키는 예시 계산이다. 실제 예측이나 금융 추천 산식이 아니다. */
export function financeProjection(preview) {
  let balance = preview.openingBalance
  let settlement = 0
  let expense = 0
  const points = [{ date: preview.asOfDate, balance, settlement: 0, expense: 0 }]
  for (const entry of preview.entries) {
    settlement += entry.settlement
    expense += entry.expense
    balance += entry.settlement - entry.expense
    points.push({ ...entry, balance })
  }
  const lowest = points.reduce((best, point) => point.balance < best.balance ? point : best)
  return {
    points, settlement, expense, finalBalance: balance, lowest,
    shortfall: Math.max(0, preview.operatingMinimum - lowest.balance),
  }
}

export function formatFinanceAmount(amount, signed = false) {
  if (amount == null || !Number.isFinite(amount)) return '—'
  return amount !== 0 && amount % 10000 === 0
    ? `${won(amount / 10000, signed)}만원`
    : formatCashflowAmount(amount, signed)
}

/** 좁은 달력 칸에서는 큰 금액만 만원 단위로 줄인다. 상세에는 원 단위를 쓴다. */
export function financeCalendarAmount(amount, direction) {
  const sign = direction === 'OUT' ? '−' : '+'
  return `${sign}${amount >= 100000 ? `${won(amount / 10000)}만` : won(amount)}`
}
