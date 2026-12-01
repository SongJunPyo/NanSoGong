/** 날짜는 API가 준 날짜를 사용한다. 행사 전체 기간으로 분류하며 조회 월에서 잘라 계산하지 않는다. */
export const EVENT_DURATIONS = {
  DAY: { label: '당일', description: '1일' },
  SHORT: { label: '단기', description: '2~7일' },
  LONG: { label: '장기', description: '8일 이상' },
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

export const calendarRequestKey = ({ year, month, radiusMeters }) => `${year}-${month}:${radiusMeters}`
