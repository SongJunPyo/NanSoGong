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
export const homeComparisonLabel = (sales) => sales?.comparison
  ? `${formatCalendarDate(sales.comparison.from)} 하루 전체 대비 · 오늘은 진행 중입니다.`
  : '비교 자료 미확보'

export function inventoryTask(item) {
  const status = {
    SHORTAGE: { severity: 'urgent', tag: '부족', description: '추정 재고가 0이거나 발주 검토 기준 이하예요. 실제 재고와 기록을 확인해 주세요.' },
    CHECK_NEEDED: { severity: 'warning', tag: '기록 확인', description: '재고 기록을 확인해 주세요. 추정 수량은 실제 실사 수량과 다를 수 있어요.' },
    NOT_INITIALIZED: { severity: 'normal', tag: '초기 재고', description: '초기 재고를 입력하면 추정 재고를 계산할 수 있어요.' },
  }[item.status]
  return status ? { id: `inventory:${item.itemId}`, title: item.name, ...status } : null
}

const stockQuantity = (value, unit) => {
  if (value == null) return '확인 불가'
  const quantity = Number(value)
  if (unit !== 'EA') return `${quantity}${({ G: 'g', ML: 'ml' })[unit] ?? unit}`
  // 작은 양·음수를 반올림해 재고 0으로 보이지 않게 한다. 실제 계산·부족 판정은 서버 값을 따른다.
  if (quantity > 0 && quantity < 1) return '1개 미만'
  if (quantity < 0 && quantity > -1) return '기록 확인 필요'
  return `${Number.isInteger(quantity) ? '' : '약 '}${quantity.toLocaleString('ko-KR', { maximumFractionDigits: 0 })}개`
}

/** 기존 현황 카드의 모양에 서버가 제공한 재고 사실만 넣는다. AI 예측·발주안을 만들지 않는다. */
export function homeInventoryCard(item) {
  const task = inventoryTask(item)
  const title = {
    SHORTAGE: `${item.name} 재고가 부족해요`,
    CHECK_NEEDED: `${item.name} 재고 기록을 확인해 주세요`,
    NOT_INITIALIZED: `${item.name} 초기 재고를 입력해 주세요`,
  }[item.status] ?? `${item.name} 재고를 확인해 주세요`
  return {
    title,
    severity: task?.severity ?? 'normal',
    tag: task?.tag ?? '확인',
    headline: item.estimatedQty == null ? '수량을 확인할 수 없어요.' : Number(item.estimatedQty) < 0 ? '재고 기록을 확인해 주세요.' : `${stockQuantity(item.estimatedQty, item.unit)} 남음${item.reorderPoint != null ? ` · 발주 검토 기준 ${stockQuantity(item.reorderPoint, item.unit)}` : ''}`,
    description: task?.description,
    facts: [
      { label: '추정 재고', value: stockQuantity(item.estimatedQty, item.unit), warn: item.status === 'SHORTAGE' },
      { label: '발주 검토 기준', value: stockQuantity(item.reorderPoint, item.unit) },
      { label: '기준점', value: homeTimestamp(item.baseAt) },
    ],
  }
}
