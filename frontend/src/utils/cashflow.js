import { todayDateKey } from './format.js'

const DAY_MS = 86400000
export const CASHFLOW_PAGE_SIZE = 10
export const CASHFLOW_MAX_DAYS = 366

export function cashflowDefaultRange(now = new Date()) {
  const to = todayDateKey(now)
  return { from: `${to.slice(0, 7)}-01`, to }
}

/** 조회 범위 밖 달로 이동하면 그 달을 새로 조회한다. 현재 달은 오늘까지만 본다. */
export function cashflowMonthRange(monthKey, today = todayDateKey()) {
  const from = `${monthKey}-01`
  const last = new Date(`${from}T00:00:00Z`)
  last.setUTCMonth(last.getUTCMonth() + 1, 0)
  return { from, to: last.toISOString().slice(0, 10) < today ? last.toISOString().slice(0, 10) : today }
}

/** 조회 중인 첫·마지막 달은 부분 기간의 경계 안에서 날짜를 고른다. */
export function cashflowMonthSelection(monthKey, range) {
  if (monthKey === range.to.slice(0, 7)) return range.to
  if (monthKey === range.from.slice(0, 7)) return range.from
  return `${monthKey}-01`
}

export function cashflowRangeError({ from, to }, { maxDays = CASHFLOW_MAX_DAYS, limitMessage } = {}) {
  if (!from || !to) return '시작일과 종료일을 모두 선택해 주세요.'
  const validDate = (value) => /^\d{4}-\d{2}-\d{2}$/.test(value)
    && Number.isFinite(Date.parse(value)) && new Date(value).toISOString().slice(0, 10) === value
  if (!validDate(from) || !validDate(to)) return '올바른 날짜를 선택해 주세요.'
  if (from > to) return '종료일은 시작일보다 빠를 수 없어요.'
  if ((Date.parse(to) - Date.parse(from)) / DAY_MS + 1 > maxDays) return limitMessage ?? `조회 기간은 최대 ${maxDays}일까지 선택할 수 있어요.`
  return ''
}

export function cashflowDayKnown(day) {
  return day != null && [day.inAmount, day.outAmount, day.netAmount].every((amount) => amount != null)
}

export function cashflowDayLabel(day, { receivedFrom, syncedUntil }) {
  if (cashflowDayKnown(day)) return ''
  if (receivedFrom && day.date < receivedFrom) return '수집 시작 전'
  if (syncedUntil && day.date > todayDateKey(new Date(syncedUntil))) return '아직 받지 못함'
  return '확인 불가'
}

export function cashflowConnectionNotice(connections) {
  if (!connections.length) return '금융 연동이 되어 있지 않아요. 연동 관리에서 연결 상태를 확인해 주세요.'
  const labels = { ERROR: '조회 오류', EXPIRED: '인증 만료', DISCONNECTED: '연동 해제' }
  const problems = [...new Set(connections.filter((connection) => connection.status !== 'CONNECTED')
    .map((connection) => labels[connection.status] ?? '연결 상태 확인 필요'))]
  return problems.length ? `금융 연동: ${problems.join(' · ')}. 이전에 받은 거래는 계속 볼 수 있어요.` : ''
}

export const CASHFLOW_CATEGORIES = {
  SETTLEMENT: '정산입금', PAYROLL: '인건비', RENT: '임대료', UTILITY: '공과금',
  SUPPLIER_PAYMENT: '거래처대금', FEE: '수수료', OTHER: '기타', NEEDS_CHECK: '확인 필요',
}

export function cashflowMonthCells(monthKey) {
  const start = new Date(`${monthKey}-01T00:00:00Z`)
  const offset = start.getUTCDay()
  const end = new Date(start)
  end.setUTCMonth(end.getUTCMonth() + 1, 0)
  const count = end.getUTCDate()
  return Array.from({ length: Math.ceil((offset + count) / 7) * 7 }, (_, index) => {
    const day = index - offset + 1
    return day > 0 && day <= count ? `${monthKey}-${String(day).padStart(2, '0')}` : null
  })
}

export function shiftCashflowMonth(monthKey, offset) {
  const date = new Date(`${monthKey}-01T00:00:00Z`)
  date.setUTCMonth(date.getUTCMonth() + offset)
  return date.toISOString().slice(0, 7)
}
