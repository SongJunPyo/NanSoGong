import { formatCalendarDate, formatCashflowSyncedAt, todayDateKey } from '../../utils/format.js'

export const HOME_CALENDAR_TYPES = {
  HOLIDAY: { label: '공휴일', dot: 'bg-danger' },
  EVENT: { label: '지역 행사', dot: 'bg-amber-500' },
  DELIVERY: { label: '입고 예정', dot: 'bg-woori-blue' },
  CUSTOM: { label: '직접 등록', dot: 'bg-success' },
}
export const HOME_SOURCES = { KASI: '공휴일', TOUR_API: '주변 행사', PURCHASE_ORDER: '입고 예정' }

export function calendarNotices(data) {
  if (!data) return []
  const notices = (data.sources ?? []).flatMap((source) => {
    const name = HOME_SOURCES[source.source] ?? source.source
    const list = []
    if (!source.available) list.push(`${name}: ${source.error?.message ?? '불러오지 못했어요.'}`)
    if (source.mock) list.push(`${name}은 시연 데이터예요.`)
    if (source.omittedCount > 0) list.push(`${name}: 위치 미확인 ${source.omittedCount}건 제외`)
    return list
  })
  if (!data.complete) notices.push('일부 일정을 확인하지 못했어요. 표시된 일정이 전체는 아니에요.')
  return notices
}

export function calendarEvents(data) {
  return (data?.entries?.content ?? []).map((entry) => ({
    ...entry,
    description: [entry.mock ? '시연 데이터' : HOME_SOURCES[entry.source] ?? entry.source,
      entry.type === 'HOLIDAY' ? '매장 휴무와는 별개예요.' : entry.type === 'DELIVERY' ? '실제 도착 후 입고를 확인해 주세요.' : null].filter(Boolean).join(' · '),
  }))
}

/** 시간표가 없으면 휴무로 추측하지 않는다. 자정을 넘는 표는 당일/전일 시간표를 함께 확인한다. */
export function homeOpenState(store, now = new Date()) {
  if (!store) return { label: '영업시간 확인 중', open: false }
  const date = todayDateKey(now)
  const day = new Date(`${date}T00:00:00Z`).getUTCDay()
  const days = ['sun', 'mon', 'tue', 'wed', 'thu', 'fri', 'sat']
  const time = new Intl.DateTimeFormat('en-GB', { timeZone: 'Asia/Seoul', hour: '2-digit', minute: '2-digit', hourCycle: 'h23' }).format(now)
  const previous = store.openHours?.[days[(day + 6) % 7]]
  if (!store.closedDays?.includes(days[(day + 6) % 7]) && previous?.length === 2 && previous[0] > previous[1] && time < previous[1]) return { label: '영업 중', open: true, hours: `${previous[0]}–익일 ${previous[1]}` }
  const key = days[day]
  if (store.closedDays?.includes(key)) return { label: '오늘 휴무', open: false }
  const hours = store.openHours?.[key]
  if (!hours || hours.length !== 2) return { label: '영업시간 미설정', open: false }
  const [start, end] = hours
  // 같은 시각이 24시간 영업인지 확정할 수 없어 확인을 안내한다.
  if (start === end) return { label: '영업시간 확인 필요', open: false }
  const open = start < end ? time >= start && time < end : time >= start
  return { label: open ? '영업 중' : time < start ? '영업 전' : '영업 종료', open, hours: `${start}–${start > end ? '익일 ' : ''}${end}` }
}

export const homeSectionError = (section, fallback) => section?.available ? null : section?.error?.message ?? fallback
export const homeTimestamp = (timestamp) => timestamp ? formatCashflowSyncedAt(timestamp) : '기준 시각 확인 불가'
export const homeComparisonLabel = (sales, { isToday = true } = {}) => sales?.comparison
  ? `${formatCalendarDate(sales.comparison.from)} 하루 전체와 비교${isToday ? ' · 오늘은 진행 중' : ''}`
  : '비교 자료 미확보'

export function inventoryTask(item) {
  const status = {
    SHORTAGE: { severity: 'urgent', tag: '부족', description: '추정 재고가 0이거나 발주 검토 기준 이하예요. 실제 재고와 기록을 확인해 주세요.' },
    CHECK_NEEDED: { severity: 'warning', tag: '기록 확인', description: '재고 기록을 확인해 주세요. 추정 수량은 실제 실사 수량과 다를 수 있어요.' },
    NOT_INITIALIZED: { severity: 'normal', tag: '초기 재고', description: '초기 재고를 입력하면 추정 재고를 계산할 수 있어요.' },
  }[item.status]
  return status ? { id: `inventory:${item.itemId}`, title: item.name, ...status } : null
}

/** 홈 매출 임시 조회 조건. 서버 시계 대신 기존 기간 조회 API에 하루 범위를 전달한다. */
export function homeSalesPreviewParams(date, today) {
  if (!/^\d{4}-\d{2}-\d{2}$/.test(date ?? '') || date > today) return null
  const time = Date.parse(`${date}T00:00:00Z`)
  if (!Number.isFinite(time) || new Date(time).toISOString().slice(0, 10) !== date) return null
  const previousWeek = new Date(time - 7 * 86400000).toISOString().slice(0, 10)
  if (!/^\d{4}-\d{2}-\d{2}$/.test(previousWeek)) return null
  return { from: date, to: date, groupBy: 'DAY', compareFrom: previousWeek, compareTo: previousWeek }
}

/** 과거 날짜는 한국 시간의 해당 날짜 말일까지 기록을 읽는다. */
export function homeInventoryPreviewAt(date, today) {
  return date !== today && homeSalesPreviewParams(date, today) ? `${date}T23:59:59.999999+09:00` : null
}
