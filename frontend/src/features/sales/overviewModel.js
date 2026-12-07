import { todayDateKey } from '../../utils/format.js'
import { won } from '../../lib/format.js'
import { formatSalesDate, previousMonth, salesDateRangeLabel } from './analytics.js'
import { endedRange } from './salesAnalysisModel.js'
import { salesOverviewRangeError } from './salesModel.js'

export const OVERVIEW_PERIODS = [{ value: 'DAY', label: '일간' }, { value: 'WEEK', label: '주간' }, { value: 'MONTH', label: '월간' }, { value: 'YEAR', label: '연간' }]
const date = (key) => new Date(`${key}T00:00:00Z`)
const key = (value) => value.toISOString().slice(0, 10)
export const overviewAddDays = (value, days) => key(new Date(date(value).getTime() + days * 86400000))
const min = (a, b) => a < b ? a : b
const monthStart = (value, offset = 0) => { const d = date(value); return key(new Date(Date.UTC(d.getUTCFullYear(), d.getUTCMonth() + offset, 1))) }
const previousYear = (value) => { const d = date(value); const last = new Date(Date.UTC(d.getUTCFullYear() - 1, d.getUTCMonth() + 1, 0)).getUTCDate(); return key(new Date(Date.UTC(d.getUTCFullYear() - 1, d.getUTCMonth(), Math.min(d.getUTCDate(), last)))) }

export function overviewRange(mode, anchor, today) {
  if (mode === 'WEEK') {
    const from = overviewAddDays(anchor, -((date(anchor).getUTCDay() + 6) % 7))
    return { from, to: min(overviewAddDays(from, 6), today) }
  }
  if (mode === 'MONTH') return { from: monthStart(anchor), to: min(overviewAddDays(monthStart(anchor, 1), -1), today) }
  if (mode === 'YEAR') return { from: `${anchor.slice(0, 4)}-01-01`, to: min(`${anchor.slice(0, 4)}-12-31`, today) }
  return { from: anchor, to: anchor }
}

export function overviewShift(range, mode, step, today) {
  const days = Math.round((date(range.to) - date(range.from)) / 86400000) + 1
  const anchor = mode === 'MONTH' ? monthStart(range.from, step)
    : mode === 'YEAR' ? `${Number(range.from.slice(0, 4)) + step}-01-01`
      : overviewAddDays(range.from, step * (mode === 'WEEK' ? 7 : mode === 'CUSTOM' ? days : 1))
  if (anchor > today) return null
  return mode === 'CUSTOM' ? { from: anchor, to: min(overviewAddDays(anchor, days - 1), today) } : overviewRange(mode, anchor, today)
}

export function overviewComparison(range, mode) {
  if (mode === 'DAY' || mode === 'WEEK' || mode === 'CUSTOM' && range.from === range.to) return { from: overviewAddDays(range.from, -7), to: overviewAddDays(range.to, -7) }
  if (mode === 'MONTH') return { from: previousMonth(range.from), to: previousMonth(range.to) }
  if (mode === 'YEAR') return { from: previousYear(range.from), to: previousYear(range.to) }
  const days = Math.round((date(range.to) - date(range.from)) / 86400000) + 1
  return { from: overviewAddDays(range.from, -days), to: overviewAddDays(range.from, -1) }
}

export function overviewComparisonLabel(range, mode, today) {
  if (mode === 'DAY' || mode === 'CUSTOM' && range.from === range.to) return `지난주 ${['일', '월', '화', '수', '목', '금', '토'][date(range.from).getUTCDay()]}요일${range.to === today ? ' 하루 전체' : ''}`
  return ({ WEEK: '지난주 같은 기간', MONTH: '지난달 같은 기간', YEAR: '지난해 같은 기간' })[mode] ?? `직전 ${salesDateRangeLabel(overviewComparison(range, mode))}`
}

/** 요약 카드에서도 실제 비교 날짜와 기준을 함께 표시한다. 하루 직접 지정과 일간은 같은 기준이다. */
export function overviewComparisonCaption(range, mode) {
  const compare = overviewComparison(range, mode)
  const label = mode === 'DAY' || mode === 'CUSTOM' && range.from === range.to ? '지난주 같은 요일'
    : ({ WEEK: '지난주 같은 기간', MONTH: '지난달 같은 기간', YEAR: '지난해 같은 기간' })[mode] ?? '직전 같은 기간'
  return `${label}(${compare.from === compare.to ? formatSalesDate(compare.from) : salesDateRangeLabel(compare)})`
}

export function overviewChangeText(change, label) {
  if (change?.amount == null) return '비교할 매출 자료가 아직 없어요.'
  const amount = Number(change.amount)
  if (!Number.isFinite(amount)) return '비교할 매출 자료를 확인할 수 없어요.'
  if (amount === 0) return `실매출이 ${label}와 같아요.`
  return `실매출이 ${label}보다 ${won(Math.abs(amount))}원 ${amount > 0 ? '높아요' : '낮아요'}.`
}

/** 오늘 하루는 AI 서버가 받지 않는다. 기본 일간 화면에서는 어제까지 최근 7일을 분석한다. */
export function overviewAnalysisPeriod(range, mode, today) {
  const ended = endedRange(range, today) ?? { from: overviewAddDays(today, -7), to: overviewAddDays(today, -1) }
  const singleDay = mode === 'DAY' || range.from === range.to
  const compare = overviewComparison(ended, singleDay && range.to < today ? 'DAY' : 'CUSTOM')
  return { ...ended, compareFrom: compare.from, compareTo: compare.to }
}

export function overviewChartOptions(mode) {
  if (mode === 'DAY') return [{ value: 'HOUR_AVERAGE', label: '시간대별 평균' }, { value: 'DAY', label: '일별' }]
  const average = [{ value: 'WEEKDAY', label: '요일별 평균' }, { value: 'HOUR_AVERAGE', label: '시간대별 평균' }]
  if (mode === 'WEEK') return [{ value: 'WEEK', label: '주별' }, ...average]
  if (mode === 'MONTH') return [{ value: 'MONTH', label: '월별' }, ...average]
  if (mode === 'YEAR') return [{ value: 'YEAR', label: '연도별' }, { value: 'MONTH', label: '월별' }, ...average]
  return [{ value: 'DAY', label: '일별' }, { value: 'HOUR', label: '시간대별' }, { value: 'WEEK', label: '주별' }, { value: 'MONTH', label: '월별' }]
}

export function overviewTrendParams(range, mode, view, today = todayDateKey()) {
  const cutoff = view === 'WEEK' ? overviewAddDays(overviewRange('WEEK', today, today).from, -1)
    : view === 'MONTH' ? overviewAddDays(monthStart(today), -1) : overviewAddDays(today, -1)
  const to = ['DAY', 'WEEK', 'MONTH'].includes(view) ? min(range.to, cutoff) : range.to
  if (view === 'WEEK') return { from: overviewAddDays(overviewRange('WEEK', to, to).from, -35), to, groupBy: 'WEEK' }
  if (view === 'MONTH') return { from: mode === 'YEAR' && range.from <= to ? range.from : monthStart(to, -7), to, groupBy: 'MONTH' }
  if (view === 'DAY' && mode === 'DAY') return { from: overviewAddDays(to, -6), to, groupBy: 'DAY' }
  return { from: min(range.from, to), to, groupBy: view === 'HOUR' ? 'HOUR' : 'DAY' }
}

export function overviewRangeError(range, today) {
  return salesOverviewRangeError(range) || (range.to > today ? '오늘까지의 날짜를 선택해 주세요.' : '')
}

/** 한 달력에서 두 번 클릭한다. 두 번째가 더 이르면 양끝을 바꿔 정상 범위로 만든다. */
export function selectOverviewDate(selection, clicked) {
  if (selection.next !== 'to') return { from: clicked, to: clicked, next: 'to' }
  return { from: min(selection.from, clicked), to: selection.from > clicked ? selection.from : clicked, next: 'from' }
}

/** 조회 기간의 요일별 영업시간. 마감 시각의 시간대까지 표시하며 미확인 설정은 24시간을 유지한다. */
export function overviewBusinessHours(store, range) {
  const all = Array.from({ length: 24 }, (_, hour) => hour)
  const from = date(range?.from)
  const to = date(range?.to)
  if (!store?.openHours || !Number.isFinite(from.getTime()) || !Number.isFinite(to.getTime()) || from > to) return all
  const weekdays = ['sun', 'mon', 'tue', 'wed', 'thu', 'fri', 'sat']
  const days = Math.min(7, Math.round((to - from) / 86400000) + 1)
  const hours = new Set()
  const minutes = (value) => {
    const match = /^(\d{2}):(\d{2})(?::00)?$/.exec(value ?? '')
    return match && Number(match[1]) < 24 && Number(match[2]) < 60 ? Number(match[1]) * 60 + Number(match[2]) : null
  }
  for (let offset = 0; offset < days; offset += 1) {
    const day = weekdays[(from.getUTCDay() + offset) % 7]
    if (store.closedDays?.includes(day)) continue
    const schedule = store.openHours[day]
    if (!Array.isArray(schedule) || schedule.length !== 2) return all
    const start = minutes(schedule[0])
    const end = minutes(schedule[1])
    if (start == null || end == null || start === end) return all
    const last = end < start ? end + 1440 : end
    for (let hour = Math.floor(start / 60); hour <= Math.floor(last / 60); hour += 1) hours.add(hour % 24)
  }
  if (!hours.size || hours.size === 24) return all
  const sorted = [...hours].sort((a, b) => a - b)
  if (hours.has(0) && hours.has(23)) {
    // 자정을 넘는 영업은 가장 긴 휴업 구간 뒤부터 이어서 표시한다.
    let start = 0, largestGap = 0
    sorted.forEach((hour, index) => {
      const next = (index + 1) % sorted.length
      const gap = (sorted[next] - hour + 24) % 24
      if (gap > largestGap) { largestGap = gap; start = next }
    })
    return [...sorted.slice(start), ...sorted.slice(0, start)]
  }
  return sorted
}

/** 미수신은 제외하고 최고값 한 칸만 고른다. 동률이면 앞선 시간대를 유지한다. */
export function overviewPeakIndex(buckets, metric) {
  return buckets.reduce((peak, bucket, index) => {
    if (bucket[metric] == null || !Number.isFinite(Number(bucket[metric]))) return peak
    return peak == null || Number(bucket[metric]) > Number(buckets[peak][metric]) ? index : peak
  }, null)
}
