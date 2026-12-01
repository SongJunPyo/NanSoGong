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

const stockQuantity = (value, unit) => value == null ? '확인 불가' : `${Number(value)}${({ G: 'g', ML: 'ml', EA: '개' })[unit] ?? unit}`

/** 기존 현황 카드의 모양에 서버가 제공한 재고 사실만 넣는다. AI 예측·발주안을 만들지 않는다. */
export function homeInventoryCard(item, { historical = false } = {}) {
  const task = historical ? null : inventoryTask(item)
  const title = historical ? `${item.name}의 추정 재고예요` : {
    SHORTAGE: `${item.name} 재고가 부족해요`,
    CHECK_NEEDED: `${item.name} 재고 기록을 확인해 주세요`,
    NOT_INITIALIZED: `${item.name} 초기 재고를 입력해 주세요`,
  }[item.status] ?? `${item.name} 재고를 확인해 주세요`
  return {
    title,
    severity: task?.severity ?? 'normal',
    tag: historical ? item.initialized ? '과거 추정' : '기준점 없음' : task?.tag ?? '확인',
    headline: item.estimatedQty == null ? '수량을 확인할 수 없어요.' : `${stockQuantity(item.estimatedQty, item.unit)} 남음${!historical && item.reorderPoint != null ? ` · 발주 검토 기준 ${stockQuantity(item.reorderPoint, item.unit)}` : ''}`,
    description: historical ? item.initialized ? '선택한 날짜까지의 초기 재고·실사·변동 기록으로 계산한 추정 수량이에요.' : '선택한 날짜 이전의 기준점이 없어 수량을 계산할 수 없어요. 0이라는 뜻은 아니에요.' : task?.description,
    facts: [
      { label: '추정 재고', value: stockQuantity(item.estimatedQty, item.unit), warn: !historical && item.status === 'SHORTAGE' },
      ...(!historical ? [{ label: '발주 검토 기준', value: stockQuantity(item.reorderPoint, item.unit) }] : []),
      { label: '기준점', value: homeTimestamp(item.baseAt) },
      ...(historical ? [{ label: '기록 조회 기준', value: homeTimestamp(item.asOf) }] : []),
    ],
  }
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
