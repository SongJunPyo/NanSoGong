const seoulDate = new Intl.DateTimeFormat('en-CA', {
  timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit',
})
const seoulTime = new Intl.DateTimeFormat('ko-KR', {
  timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23',
})
const seoulWeekday = new Intl.DateTimeFormat('ko-KR', { timeZone: 'Asia/Seoul', weekday: 'short' })

export function todayDateKey(date = new Date()) {
  const parts = Object.fromEntries(seoulDate.formatToParts(date).map(({ type, value }) => [type, value]))
  return `${parts.year}-${parts.month}-${parts.day}`
}

export function formatCalendarMonth(dateKey) {
  const [year, month] = dateKey.split('-').map(Number)
  return `${year}년 ${month}월`
}

export function formatStoreDate(date = new Date()) {
  const [, month, day] = todayDateKey(date).split('-').map(Number)
  return `${month}.${day} ${seoulWeekday.format(date)}`
}

export function formatCalendarDate(dateKey) {
  const [, month, day] = dateKey.split('-').map(Number)
  return `${month}월 ${day}일`
}

export function formatNotificationTime(timestamp) {
  const date = new Date(timestamp)
  const time = seoulTime.format(date)
  const dateKey = todayDateKey(date)
  return dateKey === todayDateKey() ? time : `${formatCalendarDate(dateKey)} ${time}`
}

/** 미수신 금액과 실제 0원을 구분한다. */
export function formatCashflowAmount(amount, signed = false) {
  if (amount == null || !Number.isFinite(Number(amount))) return '확인 불가'
  const value = Number(amount)
  const prefix = value < 0 ? '−' : signed && value > 0 ? '+' : ''
  return `${prefix}${Math.abs(value).toLocaleString('ko-KR', { maximumFractionDigits: 2 })}원`
}

export function formatCashflowCompact(amount, direction) {
  if (amount == null) return '—'
  const prefix = amount === 0 ? '' : direction === 'IN' ? '+' : '−'
  if (amount > 0 && amount < 1000) return `${prefix}0.1만 미만`
  return `${prefix}${(amount / 10000).toLocaleString('ko-KR', { maximumFractionDigits: 1 })}만`
}

export function formatCashflowTime(timestamp) {
  return seoulTime.format(new Date(timestamp))
}

export function formatCashflowSyncedAt(timestamp) {
  if (!timestamp) return '수신 시각 확인 불가'
  const date = new Date(timestamp)
  return `${formatCalendarDate(todayDateKey(date))} ${seoulTime.format(date)} 기준`
}
