// 쿠폰 조건 직접 수정 폼 (15 조건 수정, #194 API). 폼 ↔ 조건(검증 요청 · 제안 payload 와 같은 모양) 변환과 보내기 전 확인.
// 마진 · 예산 · 기간 충돌 같은 업무 검증은 서버가 한다 (실패하면 422 + validation). 여기는 서버가 400 으로 거절할 형식만 먼저 막는다.

export const DAYS = [
  { value: 'MON', label: '월' }, { value: 'TUE', label: '화' }, { value: 'WED', label: '수' }, { value: 'THU', label: '목' },
  { value: 'FRI', label: '금' }, { value: 'SAT', label: '토' }, { value: 'SUN', label: '일' },
]
export const MAX_TIME_RANGES = 5
export const MAX_MENUS = 50

export const CHANGE_REASONS = ['할인이 너무 커요', '시간대가 안 맞아요', '메뉴를 바꾸고 싶어요', '기간을 바꾸고 싶어요']

/** 제안 payload → 폼 (입력 칸은 문자열로 둔다) */
export function formFromPayload(payload = {}) {
  return {
    name: payload.name ?? '',
    goal: payload.goal ?? null,                       // 목표는 이 화면에서 바꾸지 않는다 (운영 설정 · #258)
    menuIds: [...(payload.menuIds ?? [])],
    discountType: payload.discountType === 'RATE' ? 'RATE' : 'AMOUNT',
    discountValue: payload.discountValue == null ? '' : String(Number(payload.discountValue)),
    validFrom: payload.validFrom ?? '',
    validTo: payload.validTo ?? '',
    daysOfWeek: [...(payload.daysOfWeek ?? [])],
    timeRanges: (payload.timeRanges ?? []).map((range) => ({ start: range.start ?? '', end: range.end ?? '' })),
    issueQty: payload.issueQty == null ? '' : String(payload.issueQty),
    usageLimitQty: payload.usageLimitQty == null ? '' : String(payload.usageLimitQty),
    reason: payload.reason ?? '',
  }
}

const positiveInt = (text) => /^\d+$/.test(String(text).trim()) && Number(text) >= 1 && Number.isSafeInteger(Number(text))
const DATE = /^\d{4}-\d{2}-\d{2}$/
const TIME = /^([01]\d|2[0-3]):[0-5]\d$/

/**
 * 폼 → { condition } 또는 { errors: { 칸: 문구 } }. 요일 · 메뉴는 중복 없이, 요일은 월 → 일 순서로 보낸다.
 * 빈 요일 = 매일, 빈 시간대 = 하루 종일 (계약)
 */
export function conditionFromForm(form, { manual = false } = {}) {
  const errors = {}
  const name = form.name.trim()
  if (!name) errors.name = '쿠폰 이름을 적어 주세요.'
  else if (name.length > 100) errors.name = '쿠폰 이름은 100자까지예요.'

  const menuIds = [...new Set(form.menuIds)]
  if (!menuIds.length) errors.menuIds = '할인할 메뉴를 하나 이상 골라 주세요.'
  else if (menuIds.length > MAX_MENUS) errors.menuIds = `메뉴는 ${MAX_MENUS}개까지 고를 수 있어요.`

  const value = form.discountValue.trim()
  if (form.discountType === 'RATE') {
    // 서버는 1 ~ 99 (소수 허용, CouponSuggestService.checkShape)
    if (!/^\d+(\.\d{1,2})?$/.test(value) || Number(value) < 1 || Number(value) > 99) errors.discountValue = '할인율은 1 ~ 99% 로 적어 주세요 (소수 둘째 자리까지).'
  } else if (!positiveInt(value)) errors.discountValue = '할인액은 1원 이상 원 단위로 적어 주세요.'

  if (!DATE.test(form.validFrom) || !DATE.test(form.validTo)) errors.period = '시작일과 종료일을 골라 주세요.'
  else if (form.validFrom > form.validTo) errors.period = '종료일이 시작일보다 빨라요.'

  const ranges = form.timeRanges
  if (ranges.length > MAX_TIME_RANGES) errors.timeRanges = `시간대는 ${MAX_TIME_RANGES}개까지예요.`
  else if (ranges.some((range) => !TIME.test(range.start) || !TIME.test(range.end))) errors.timeRanges = '시간을 모두 골라 주세요.'
  else if (ranges.some((range) => range.start >= range.end)) errors.timeRanges = '끝 시각이 시작 시각보다 늦어야 해요. 자정을 넘기면 두 구간으로 나눠 주세요.'

  if (!positiveInt(form.issueQty)) errors.issueQty = '발행 수량은 1장 이상 정수로 적어 주세요.'
  if (form.usageLimitQty.trim() && !positiveInt(form.usageLimitQty)) errors.usageLimitQty = '사용 한도는 1회 이상 정수로 적거나 비워 주세요.'

  const reason = form.reason.trim()
  if (!reason && !manual) errors.reason = '추천 이유를 적어 주세요.'
  else if (reason.length > 500) errors.reason = '추천 이유는 500자까지예요.'

  if (!form.goal && !manual) errors.goal = '이 추천에는 목표가 없어 고칠 수 없어요. 다시 추천받아 주세요.'
  if (Object.keys(errors).length) return { errors }

  return {
    condition: {
      name,
      goal: form.goal,
      menuIds,
      discountType: form.discountType,
      discountValue: Number(value),
      validFrom: form.validFrom,
      validTo: form.validTo,
      timeRanges: ranges.map((range) => ({ start: range.start, end: range.end })),
      daysOfWeek: DAYS.map((day) => day.value).filter((day) => form.daysOfWeek.includes(day)),
      issueQty: Number(form.issueQty),
      usageLimitQty: form.usageLimitQty.trim() ? Number(form.usageLimitQty) : null,
      reason,
    },
  }
}

/** 이름의 명시적 시간만 반영한다. 여러 구간·자정 넘김·모호한 표현은 추측하지 않는다. */
export function couponNameTimeRanges(name, current = []) {
  if (current.length > 1) return null
  const matches = [...name.matchAll(/(?<!\d)(오전|오후)?\s*(\d{1,2})(?:시(?:\s*(\d{1,2})분)?|:(\d{2}))(?!\d)/g)]
  if (!matches.length || matches.length > 2) return null
  const minutes = matches.map((match) => {
    let hour = Number(match[2])
    const minute = Number(match[3] ?? match[4] ?? 0)
    if (minute > 59 || (match[1] ? hour < 1 || hour > 12 : hour > 23)) return null
    if (match[1]) hour = hour % 12 + (match[1] === '오후' ? 12 : 0)
    return hour * 60 + minute
  })
  if (minutes.some((value) => value == null)) return null
  const start = minutes[0]
  if (matches.length === 2 && !/^[\s~～–—-]*(?:부터)?[\s~～–—-]*$/.test(name.slice(matches[0].index + matches[0][0].length, matches[1].index))) return null
  const duration = current[0] && TIME.test(current[0].start) && TIME.test(current[0].end)
    ? Number(current[0].end.slice(0, 2)) * 60 + Number(current[0].end.slice(3)) - Number(current[0].start.slice(0, 2)) * 60 - Number(current[0].start.slice(3)) : 60
  const end = minutes[1] ?? start + duration
  if (end <= start || end >= 1440) return null
  const clock = (value) => `${String(Math.floor(value / 60)).padStart(2, '0')}:${String(value % 60).padStart(2, '0')}`
  return [{ start: clock(start), end: clock(end) }]
}

/** 고른 이유 칩 + 직접 입력 → change_reason (둘 다 없으면 null) */
export function changeReasonText(chip, text) {
  const parts = [chip, text?.trim()].filter(Boolean)
  return parts.length ? parts.join(' · ') : null
}

/** 사전 점검 보류(조건 없음) · 결정된 버전 · 대체된 버전은 고칠 수 없다. 최신 여부 · 진행 중 AI 작업은 서버가 409 로 막는다 */
export function canEdit(suggestion) {
  if (suggestion?.suggestionType !== 'COUPON') return false
  if (suggestion.status === 'NEEDS_FIX') return suggestion.evidence?.stage !== 'PRECHECK'
  return ['PENDING', 'ON_HOLD'].includes(suggestion.status)
}

/** 422 응답(err.details)의 검증 결과. 없으면 null */
export const rejectedValidation = (error) => (error?.status === 422 ? error.details?.validation ?? null : null)
