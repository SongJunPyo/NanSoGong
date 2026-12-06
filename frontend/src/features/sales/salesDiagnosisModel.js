import { won } from '../../lib/format.js'
import { formatSalesDate } from './analytics.js'
import { formatSalesCount, formatSalesWon } from './salesModel.js'

const known = (value) => value != null && Number.isFinite(Number(value))
export const diagnosisNumber = (value) => known(value) ? Number(value) : null
export const diagnosisTone = (value) => value > 0 ? 'text-danger' : value < 0 ? 'text-woori-blue' : 'text-ink-sub'
export const diagnosisValue = (value, metric) => metric === 'orderCount' ? formatSalesCount(value) : formatSalesWon(value)

export function diagnosisPeriodLabel(period) {
  if (!period?.from || !period?.to) return '기간 확인 중'
  if (period.from !== period.to) return `${formatSalesDate(period.from)}~${formatSalesDate(period.to)}`
  const weekday = ['일', '월', '화', '수', '목', '금', '토'][new Date(`${period.from}T00:00:00Z`).getUTCDay()]
  return `${formatSalesDate(period.from)}(${weekday})`
}

export function diagnosisDescription(result, period) {
  const label = diagnosisPeriodLabel(result.period ?? period)
  return result.comparePeriod?.from && result.comparePeriod?.to
    ? `${label} · ${diagnosisPeriodLabel(result.comparePeriod)}와 비교`
    : `${label} · 비교 기간 없음`
}

export function diagnosisDelta(value, metric = 'salesAmount') {
  if (!known(value)) return '비교 불가'
  if (Number(value) === 0) return '변동 없음'
  return `${Number(value) > 0 ? '▲ +' : '▼ −'}${diagnosisValue(Math.abs(Number(value)), metric)}`
}

export function diagnosisHeadline(change) {
  const amount = diagnosisNumber(change?.amount)
  return amount == null ? '비교할 매출 자료가 부족해요'
    : amount === 0 ? '매출은 이전 기간과 같아요'
      : `매출이 ${formatSalesWon(Math.abs(amount))} ${amount > 0 ? '늘었어요' : '줄었어요'}`
}

export function diagnosisSubtitle(comparison) {
  const orders = diagnosisNumber(comparison?.orderCount?.amount)
  const average = diagnosisNumber(comparison?.averageOrderValue?.amount)
  if (orders == null || average == null) return '주문 수와 객단가를 함께 확인해 보세요.'
  if (!orders && !average) return '주문 수와 객단가도 같았어요.'
  return `주문은 ${orders > 0 ? '늘고' : orders < 0 ? '줄고' : '같고'}, 객단가는 ${average > 0 ? '올랐어요' : average < 0 ? '내렸어요' : '같았어요'}.`
}

/** 미수신 시간대는 null로 유지한다. 합계가 아닌 시간대의 위치만 화면에서 맞춘다. */
export function diagnosisHours(current = [], previous = [], metric = 'salesAmount') {
  const now = new Map(current.map((bucket) => [bucket.hour, bucket]))
  const before = new Map(previous.map((bucket) => [bucket.hour, bucket]))
  return Array.from({ length: 24 }, (_, hour) => ({ hour,
    current: diagnosisNumber(now.get(hour)?.[metric]), previous: diagnosisNumber(before.get(hour)?.[metric]),
  }))
}

/** 차트 탐색용 보조 계산이다. 서버의 기간 합계·객단가·AI 분석 입력을 대신하지 않는다. */
export function diagnosisWindow(hours, start) {
  const pair = hours.slice(start, start + 2)
  if (pair.length !== 2 || pair.some((bucket) => bucket.current == null || bucket.previous == null)) return null
  const current = pair.reduce((sum, bucket) => sum + bucket.current, 0)
  const previous = pair.reduce((sum, bucket) => sum + bucket.previous, 0)
  return { start, end: start + 2, current, previous, delta: current - previous, label: `${start}~${start + 2}시` }
}

/** 두 시간 합계의 변화가 가장 큰 구간. 부분 수신·서로 반대 방향·100% 초과는 기여율로 단정하지 않는다. */
export function diagnosisPeak(hours, totalChange) {
  const direction = Math.sign(diagnosisNumber(totalChange) ?? 0)
  const windows = hours.slice(0, -1).map((_, index) => diagnosisWindow(hours, index)).filter(Boolean)
  const score = (window) => Math.abs(window.delta)
  const peak = windows.reduce((best, window) => !best || score(window) > score(best) ? window : best, null)
  if (!peak || !peak.delta) return null
  const ratio = direction && Math.sign(peak.delta) === direction ? peak.delta / Number(totalChange) * 100 : null
  const complete = hours.length === 24 && hours.every((bucket) => bucket.current != null && bucket.previous != null)
  const consistent = complete && Math.abs(hours.reduce((sum, bucket) => sum + bucket.current - bucket.previous, 0) - Number(totalChange)) < 0.01
  return { ...peak, share: consistent && ratio > 0 && ratio <= 100 ? Math.round(ratio) : null }
}

export function diagnosisVisibleHours(hours) {
  const active = hours.filter((bucket) => bucket.current > 0 || bucket.previous > 0)
  const first = active.length ? Math.min(6, active[0].hour) : 6
  const last = active.length ? Math.max(20, active.at(-1).hour) : 20
  return hours.filter((bucket) => bucket.hour >= first && bucket.hour <= last)
}

export function diagnosisAxis(value, metric) {
  if (metric === 'orderCount') return won(value)
  if (value >= 10000) return `${Number((value / 10000).toFixed(1))}만`
  return won(value)
}
