import { benefitText, daysText, scheduleText } from './promotionModel.js'
import { COUPON_POS_STATUSES } from './couponReadModel.js'

const WEEKDAYS = ['SUN', 'MON', 'TUE', 'WED', 'THU', 'FRI', 'SAT']

/** 등록 기간·적용 요일이 확인된 쿠폰만 날짜 일정으로 만든다. 취소·대체 버전과 화면 시연은 제외한다. */
export function couponCalendarEvents(items, dates) {
  const events = []
  let unknownSchedule = false
  for (const { coupon, conditions, conditionsReadable } of items) {
    if (coupon.managementStatus !== 'ACTIVE') continue
    const inPeriod = dates.filter((date) => coupon.validFrom <= date && coupon.validTo >= date)
    if (!inPeriod.length) continue
    const rawDays = conditions?.daysOfWeek ?? conditions?.days
    if (!conditionsReadable || !Array.isArray(rawDays) || rawDays.some((day) => typeof day !== 'string' || !WEEKDAYS.includes(day.toUpperCase()))) {
      unknownSchedule = true
      continue
    }
    const days = rawDays.map((day) => day.toUpperCase())
    for (const date of inPeriod) {
      if (days.length && !days.includes(WEEKDAYS[new Date(`${date}T00:00:00Z`).getUTCDay()])) continue
      events.push({
        id: `coupon:${coupon.couponId}:${date}`,
        type: 'COUPON',
        title: coupon.name,
        startDate: date,
        endDate: date,
        periodStartDate: coupon.validFrom,
        periodEndDate: coupon.validTo,
        couponId: coupon.couponId,
        description: [
          conditions.discountValue != null && ['AMOUNT', 'RATE'].includes(conditions.discountType) ? benefitText(conditions) : '할인 조건 확인 필요',
          Array.isArray(conditions.timeRanges) ? scheduleText({ ...conditions, daysOfWeek: days }) : `${daysText(days)} · 이용 시간 확인 필요`,
          COUPON_POS_STATUSES[coupon.posSyncStatus] ?? 'POS 반영 상태 확인 필요',
        ].join(' · '),
      })
    }
  }
  return { events, unknownSchedule }
}
