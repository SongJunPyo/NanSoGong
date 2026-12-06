/** 날짜는 API가 준 날짜를 사용한다. 행사 전체 기간으로 분류하며 조회 월에서 잘라 계산하지 않는다. */
export const EVENT_DURATIONS = {
  DAY: { label: '당일', description: '1일' },
  SHORT: { label: '단기', description: '2~7일' },
  LONG: { label: '장기', description: '8일 이상' },
}

export const CALENDAR_CATEGORIES = [
  { key: 'EVENT', label: '행사', color: 'bg-[#FF933E]', tint: 'bg-[#FF933E]/10', text: 'text-[#384959]' },
  { key: 'RESERVATION', label: '예약', color: 'bg-[#FFCB56]', tint: 'bg-[#FFCB56]/15', text: 'text-[#384959]' },
  { key: 'DELIVERY', label: '입고', color: 'bg-[#FFE9A9]', tint: 'bg-[#FFE9A9]/30', text: 'text-[#384959]' },
  { key: 'COUPON', label: '쿠폰', color: 'bg-[#73A5CA]', tint: 'bg-[#73A5CA]/12', text: 'text-[#384959]' },
]

/** 직접 등록은 선택한 종류로 구분한다. 공휴일·기타 운영 일정은 행사색으로 표시한다. */
export function calendarCategory(event) {
  if (event.type === 'COUPON' || event.kind === '쿠폰'
      || event.type === 'CUSTOM' && /^쿠폰(?: ·|$)/u.test(event.description ?? '')) return 'COUPON'
  if (event.type === 'DELIVERY' || event.kind === '입고 예정') return 'DELIVERY'
  if (event.type === 'RESERVATION' || event.kind === '예약' || event.kind === '단체 주문'
      || event.type === 'CUSTOM' && /^(예약|단체 주문)(?: ·|$)/u.test(event.description ?? '')) return 'RESERVATION'
  return 'EVENT'
}

export function eventDuration(event) {
  const days = (Date.parse(`${event.endDate ?? event.startDate}T00:00:00Z`) - Date.parse(`${event.startDate}T00:00:00Z`)) / 86400000 + 1
  return days <= 1 ? 'DAY' : days <= 7 ? 'SHORT' : 'LONG'
}

export function filterCalendarEvents(events, duration = 'ALL') {
  return events.filter((event) => event.type !== 'EVENT' || duration === 'ALL' || eventDuration(event) === duration)
}

/** 공휴일을 긴 행사 제목 뒤에 숨기지 않는다. 행사 제목은 팝업에서 모두 확인한다. */
export function calendarDaySummary(events) {
  return {
    holidays: events.filter((event) => event.type === 'HOLIDAY'),
    custom: events.filter((event) => event.type === 'CUSTOM'),
    eventCount: events.filter((event) => event.type === 'EVENT').length,
    deliveryCount: events.filter((event) => event.type === 'DELIVERY').length,
  }
}
