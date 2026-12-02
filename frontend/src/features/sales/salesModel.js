import { won } from '../../lib/format.js'
import { formatCashflowSyncedAt } from '../../utils/format.js'
import { formatSalesDate, previousMonth } from './analytics.js'
import { EXPENSE_CATEGORIES } from './expenseModel.js'

/**
 * 매출 보기 · 캘린더 화면 계산 (UF-17 1 ~ 4단계).
 * 서버의 null 은 '받지 못함'이라 0원으로 바꾸지 않고 '—' 로 보여 준다 (domain.md 매출 집계 10).
 */
const DAY_MS = 86400000
const addDays = (date, n) => new Date(Date.parse(`${date}T00:00:00Z`) + n * DAY_MS).toISOString().slice(0, 10)
const daysBetween = (from, to) => Math.round((Date.parse(`${to}T00:00:00Z`) - Date.parse(`${from}T00:00:00Z`)) / DAY_MS)

export const SALES_PRESETS = [
  { value: 'today', label: '오늘' },
  { value: 'week', label: '이번 주' },
  { value: 'month', label: '이번 달' },
]

export const SALES_GROUP_BY_ITEMS = [
  { value: 'HOUR', label: '시간' },
  { value: 'DAY', label: '일' },
  { value: 'WEEK', label: '주' },
  { value: 'MONTH', label: '월' },
]

/** 오늘 · 이번 주(월요일 시작) · 이번 달. today 는 한국 날짜 'YYYY-MM-DD' */
export function salesPresetRange(preset, today) {
  if (preset === 'today') return { from: today, to: today }
  if (preset === 'week') {
    const weekday = (new Date(`${today}T00:00:00Z`).getUTCDay() + 6) % 7
    return { from: addDays(today, -weekday), to: today }
  }
  return { from: `${today.slice(0, 7)}-01`, to: today }
}

/**
 * 비교 기간 기본값 (domain.md 매출 집계 12 에서 화면이 정한다).
 * 오늘 → 어제, 이번 주 → 지난주 같은 요일까지, 이번 달 → 지난달 같은 날까지, 직접 지정 → 바로 앞 같은 길이.
 */
export function salesComparisonRange(range, preset) {
  if (preset === 'today') return { from: addDays(range.from, -1), to: addDays(range.to, -1) }
  if (preset === 'week') return { from: addDays(range.from, -7), to: addDays(range.to, -7) }
  if (preset === 'month') return { from: previousMonth(range.from), to: previousMonth(range.to) }
  const length = daysBetween(range.from, range.to) + 1
  return { from: addDays(range.from, -length), to: addDays(range.from, -1) }
}

/** 이번 주·이번 달은 선택 의도를 따르고, 직접 지정은 실제 조회 일수로 정한다. */
export function salesDefaultGroupBy({ from, to }, preset = 'custom') {
  if (preset === 'week') return 'DAY'
  if (preset === 'month') return 'WEEK'
  const days = daysBetween(from, to) + 1
  if (days <= 1) return 'HOUR'
  if (days <= 7) return 'DAY'
  return from.slice(0, 7) === to.slice(0, 7) ? 'WEEK' : 'MONTH'
}

export function salesTrendNotice({ from, to }, groupBy, preset = 'custom') {
  const days = daysBetween(from, to) + 1
  if (groupBy === 'HOUR' && (days !== 1 || preset === 'week' || preset === 'month')) return '시간대별 매출 추이를 보려면 하루만 설정해 주세요.'
  if (groupBy === 'DAY' && preset === 'month') return '이번 달 매출은 주별 추이로 확인해 주세요. 일별 추이는 2~7일을 직접 설정해 주세요.'
  if (groupBy === 'DAY' && days < 2 && preset !== 'week') return '일별 매출 추이를 보려면 최소 2일을 설정해 주세요.'
  if (groupBy === 'DAY' && days > 7) return '8일 이상 조회할 때는 주별 또는 월별 매출 추이로 확인해 주세요.'
  if (groupBy === 'WEEK' && days < 7 && preset !== 'month') return '주별 매출 추이를 보려면 일주일(7일) 이상 설정해 주세요.'
  if (groupBy === 'MONTH' && from.slice(0, 7) === to.slice(0, 7)) return '월별 매출 추이를 보려면 다른 월을 포함해 설정해 주세요.'
  return ''
}

const isKnown = (value) => value != null && Number.isFinite(Number(value))

export function formatSalesWon(amount) {
  return isKnown(amount) ? `${won(Math.round(Number(amount)))}원` : '—'
}

export function formatSalesCount(count) {
  return isKnown(count) ? `${won(Number(count))}건` : '—'
}

/** 달력 칸 금액 (만원 단위). 0원은 '0', 받지 못한 날은 '—' */
export function formatSalesCompact(amount) {
  if (!isKnown(amount)) return '—'
  const value = Number(amount)
  if (value === 0) return '0'
  if (Math.abs(value) < 1000) return '0.1만 미만'
  return `${(value / 10000).toLocaleString('ko-KR', { maximumFractionDigits: 1 })}만`
}

/** 증감률. 서버가 null 을 주면(비교 쪽이 0 이거나 받지 못함) 0% 가 아니라 '비교 불가' */
export function formatSalesRate(change) {
  if (!change || !isKnown(change.rate)) return '비교 불가'
  const rate = Number(change.rate)
  return `${rate > 0 ? '+' : rate < 0 ? '−' : ''}${Math.abs(rate).toFixed(1)}%`
}

export function formatSalesChangeAmount(change, unit = '원') {
  if (!change || !isKnown(change.amount)) return ''
  const amount = Math.round(Number(change.amount))
  return `${amount > 0 ? '+' : amount < 0 ? '−' : ''}${won(Math.abs(amount))}${unit}`
}

export const salesChangeDirection = (change) => (!change || !isKnown(change.rate) ? 0 : Math.sign(Number(change.rate)))

/** 받지 못한 날의 이유 (매출은 판매가 들어온 날을 범위 밖이어도 보여 주므로 범위 앞쪽만 따로 부른다) */
export function salesDayLabel(date, { receivedFrom } = {}) {
  if (receivedFrom && date < receivedFrom) return '수집 시작 전'
  return '받은 자료 없음'
}

export function salesReceivedLabel({ receivedFrom, syncedUntil }) {
  if (!receivedFrom) return '아직 받은 판매 자료가 없어요.'
  return `받은 판매: ${formatSalesDate(receivedFrom, true)}부터 · ${syncedUntil ? `POS ${formatCashflowSyncedAt(syncedUntil)}` : 'POS 마지막 동기화 시각 확인 불가'}`
}

/** POS(TOSS_PLACE) 연동 상태 안내. 문제가 없으면 빈 문자열 */
export function salesConnectionNotice(connections = []) {
  if (!connections.length) return 'POS 연동이 되어 있지 않아요. 연동 관리에서 연결 상태를 확인해 주세요.'
  const labels = { ERROR: '조회 오류', EXPIRED: '인증 만료', DISCONNECTED: '연동 해제' }
  const problems = [...new Set(connections.filter((connection) => connection.status !== 'CONNECTED')
    .map((connection) => labels[connection.status] ?? '연결 상태 확인 필요'))]
  return problems.length ? `POS 연동: ${problems.join(' · ')}. 이전에 받은 판매는 계속 볼 수 있어요.` : ''
}

/**
 * 재무 캘린더 운영 비용 안내 (domain.md 재무 캘린더 비용 4 · 5). 비용 적용일 기준이고 매출과 더하지 않는다.
 * 미확인 분류가 있으면 0원이 실제 0원인지 알 수 없다고 알린다.
 */
export function salesExpenseNotice({ unconfirmed = [] } = {}) {
  const categories = [...new Set(unconfirmed.map((item) => EXPENSE_CATEGORIES[item.category] ?? item.category))]
  return categories.length
    ? `${categories.join(' · ')} 비용을 아직 확인하지 않았어요. 비용이 없는 날이 실제로 0원인지 알 수 없어요.`
    : ''
}

/** 달력 칸의 운영 비용 (만원 단위). 0원이면 칸을 비운다 (미확인이면 0원으로 단정하지 않으므로 함께 비운다) */
export const formatSalesExpenseCompact = (amount) => (isKnown(amount) && Number(amount) > 0 ? formatSalesCompact(amount) : '')

/** 추이 한 칸의 이름 */
export function salesBucketLabel(bucket, groupBy) {
  if (groupBy === 'HOUR') return `${bucket.hour}시`
  if (groupBy === 'MONTH') {
    const [year, month] = bucket.start.split('-').map(Number)
    return `${String(year).slice(2)}.${month}월`
  }
  return groupBy === 'WEEK' ? `${formatSalesDate(bucket.start)} 주` : formatSalesDate(bucket.start)
}

/**
 * 시간 추이는 판매가 있었던 첫 시간 ~ 마지막 시간만 남긴다 (새벽 빈 시간을 줄인다).
 * 전액 할인으로 매출이 0원이어도 주문이 있으면 판매가 있었던 시간이다
 */
export function trimSalesHours(buckets) {
  const sold = (bucket) => (isKnown(bucket.salesAmount) && Number(bucket.salesAmount) !== 0) || Number(bucket.orderCount ?? 0) > 0
  const first = buckets.findIndex(sold)
  if (first < 0) return []
  return buckets.slice(first, buckets.findLastIndex(sold) + 1)
}

/** 꺾은선 경로. 받지 못한 칸(null)에서 선을 끊는다 (없던 값을 이어 그리지 않는다) */
export function salesGapPath(points) {
  let drawing = false
  return points.map((point) => {
    if (point.y == null) { drawing = false; return '' }
    const command = drawing ? 'L' : 'M'
    drawing = true
    return `${command} ${point.x} ${point.y}`
  }).filter(Boolean).join(' ')
}
