// 프로모션 운영 설정 폼 (54, #149 · #163 API). 목표 코드는 #258 (contracts/coupon-suggest/README.md 목표 표).
// 예외 메뉴가 이 매장 기본 메뉴인지 같은 업무 검증은 서버가 한다. 여기는 서버가 400 으로 거절할 형식만 먼저 막는다.

export const GOALS = [
  { value: 'SLOW_HOURS', label: '한가한 시간대 매출', desc: '주문이 적은 시간대에 쓰는 쿠폰을 추천해요' },
  { value: 'SLOW_DAYS', label: '한가한 요일 매출', desc: '주문이 적은 요일에 쓰는 쿠폰을 추천해요' },
  { value: 'SLOW_MENUS', label: '덜 팔리는 메뉴 판매', desc: '최근 덜 팔린 메뉴에 거는 쿠폰을 추천해요' },
]
export const MAX_EXCLUDED_HOURS = 5
export const MAX_EXCLUDED_MENUS = 50

/** 설정 응답 → 폼. 저장한 적이 없으면(configured: false) 빈 목표 · 예산, 재조정 한도 2 */
export function formFromSettings(settings = {}) {
  return {
    goal: settings.goal ?? null,
    monthlyBudget: settings.monthlyBudget == null ? '' : String(Number(settings.monthlyBudget)),
    excludedMenuIds: [...(settings.excludedMenuIds ?? [])],
    excludedHours: (settings.excludedHours ?? []).map((range) => ({ start: range.start ?? '', end: range.end ?? '' })),
    readjustLimit: settings.readjustLimit === 1 ? 1 : 2,
  }
}

const TIME = /^([01]\d|2[0-3]):[0-5]\d$/

/** 폼 → { settings } 또는 { errors }. 금액은 쉼표를 빼고 원 단위 정수로 */
export function settingsFromForm(form) {
  const errors = {}
  if (!GOALS.some((goal) => goal.value === form.goal)) errors.goal = '목표를 골라 주세요.'

  const budget = String(form.monthlyBudget).replaceAll(',', '').trim()
  if (!/^\d+$/.test(budget) || !Number.isSafeInteger(Number(budget))) errors.monthlyBudget = '월 예산은 0원 이상 원 단위로 적어 주세요.'

  const menuIds = [...new Set(form.excludedMenuIds)]
  if (menuIds.length > MAX_EXCLUDED_MENUS) errors.excludedMenuIds = `제외 메뉴는 ${MAX_EXCLUDED_MENUS}개까지예요.`

  const hours = form.excludedHours
  if (hours.length > MAX_EXCLUDED_HOURS) errors.excludedHours = `제외 시간대는 ${MAX_EXCLUDED_HOURS}개까지예요.`
  else if (hours.some((range) => !TIME.test(range.start) || !TIME.test(range.end))) errors.excludedHours = '시간을 모두 골라 주세요.'
  else if (hours.some((range) => range.start >= range.end)) errors.excludedHours = '끝 시각이 시작 시각보다 늦어야 해요. 자정을 넘기면 두 구간으로 나눠 주세요.'

  if (![1, 2].includes(form.readjustLimit)) errors.readjustLimit = '재조정 한도는 1 ~ 2회예요.'
  if (Object.keys(errors).length) return { errors }
  return {
    settings: {
      goal: form.goal,
      monthlyBudget: Number(budget),
      excludedMenuIds: menuIds,
      excludedHours: hours.map((range) => ({ start: range.start, end: range.end })),
      readjustLimit: form.readjustLimit,
    },
  }
}

/** 저장했지만 목표가 지금 코드에 없는 값이라 비어 온 경우 (예전 값 · #258 에서 비운 재방문 · 신규 고객) */
export const needsGoalAgain = (settings) => Boolean(settings?.configured && !settings.goal)
