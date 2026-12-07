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

const CALENDAR_UNITS = [{ value: 10000, label: '만' }, { value: 100000000, label: '억' }, { value: 1000000000000, label: '조' }, { value: 10000000000000000, label: '경' }]

/** 달력 전용 축약. 반올림으로 다음 단위에 도달하면 올리고 정확한 금액은 상세에 둔다. */
export function financeCalendarAmount(amount, direction) {
  if (!Number.isFinite(amount) || amount < 0) return '—'
  if (amount === 0) return '0'
  const sign = direction === 'OUT' ? '−' : '+'
  if (amount < 100000) return `${sign}${won(amount)}`
  let index = 0
  while (index < CALENDAR_UNITS.length - 1 && Math.round(amount / CALENDAR_UNITS[index].value) >= 10000) index++
  const unit = CALENDAR_UNITS[index]
  const value = amount / unit.value
  const precision = index > 0 && value < 100 ? 10 : 1
  return `${sign}${Math.round(value * precision) / precision}${unit.label}`
}

/** 미래 날짜도 포함한 월 전체를 조회한다. 미수신/0 판단은 서버가 한다. */
export function financeCalendarRange(month) {
  if (!/^\d{4}-(0[1-9]|1[0-2])$/.test(month) || month < '1900-01' || month > '2100-12') {
    throw new RangeError('1900년부터 2100년 사이의 올바른 월을 선택해 주세요.')
  }
  const last = new Date(`${month}-01T00:00:00Z`)
  last.setUTCMonth(last.getUTCMonth() + 1, 0)
  return { from: `${month}-01`, to: last.toISOString().slice(0, 10) }
}

const knownAmount = (amount) => typeof amount === 'number' && Number.isFinite(amount) && amount >= 0
const rounded = (amount) => Number(amount.toFixed(2))

/** 계획과 입출금 기록을 더하지 않는다. 예측 누락 때 확인된 정산은 보존하되 순흐름은 확정하지 않는다. */
export function financeCalendarEntry(record, plan) {
  if (plan) {
    const settlement = knownAmount(plan.settlement) ? plan.settlement : null
    const estimate = knownAmount(plan.estimatedReceipt) ? plan.estimatedReceipt : null
    const outAmount = knownAmount(plan.expense) ? plan.expense : null
    const incomplete = settlement == null || estimate == null || outAmount == null
    const inAmount = settlement == null ? null : rounded(settlement + (estimate ?? 0))
    return { kind: 'PLAN', inAmount, outAmount, netAmount: incomplete ? null : rounded(inAmount - outAmount), incomplete }
  }
  const known = knownAmount(record?.inAmount) && knownAmount(record?.outAmount) && typeof record?.netAmount === 'number' && Number.isFinite(record.netAmount)
  return known ? { kind: 'RECORD', inAmount: record.inAmount, outAmount: record.outAmount, netAmount: record.netAmount, incomplete: false }
    : { kind: 'UNKNOWN', inAmount: null, outAmount: null, netAmount: null, incomplete: true }
}

export function financeCalendarDateLabel(date, today) {
  const weekday = ['일', '월', '화', '수', '목', '금', '토'][new Date(`${date}T00:00:00Z`).getUTCDay()]
  return `${formatCalendarDate(date)} (${weekday})${date === today ? ' · 오늘' : ''}`
}
