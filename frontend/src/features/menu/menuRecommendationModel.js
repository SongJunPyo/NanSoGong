import { addDays } from './menuModel'

export const RECOMMEND_DIRECTIONS = [
  { value: 'STOCK', label: '재료 활용 추천', description: '매장에 있는 재료를 우선 활용해요.' },
  { value: 'TREND', label: '트렌드 추천', description: '검색 트렌드를 참고해 신메뉴를 찾아요.' },
]

// 현재 신메뉴 서버의 최소 등록 품목 계약. 선택 재료 개수와 다르다.
export const MENU_MIN_REGISTERED_ITEMS = 3
export const MENU_FOCUS_LIMIT = 100
export const MENU_RECOMMEND_TYPES = [
  { value: 'DRINK', label: '음료' },
  { value: 'FOOD', label: '푸드' },
]

/** 신메뉴 시작 API의 명시적 조건과 사장님 요청을 구분한다. */
export function recommendationRequest(direction, items, prompt = '', keyword = null, menuGroup = 'DRINK') {
  return {
    direction, menuGroup, focus: prompt.trim() || null,
    itemIds: direction === 'STOCK' ? items.map((item) => item.id) : null,
    keyword: direction === 'TREND' ? keyword : null,
  }
}

export function recommendationMode(detail) {
  if (detail?.direction === 'STOCK' || detail?.direction === 'TREND') return detail.direction
  const focus = detail?.focus ?? ''
  if (focus.startsWith('[재료 활용]') || focus.includes('현재 보유한 재료를 우선 활용')) return 'STOCK'
  if (focus.startsWith('[검색 트렌드]') || focus.includes('최근 검색 트렌드에서 관심')) return 'TREND'
  return 'OTHER'
}

/** 같은 조회의 14일 실제 지수로 두 7일 평균을 비교한다. 누락 날짜·0 기준·목업으로 상승률을 만들지 않는다. */
export function twoWeekTrends(data, from) {
  if (!data || data.timeUnit !== 'date') return []
  const days = Array.from({ length: 14 }, (_, index) => addDays(from, index))
  return (data.results ?? []).map((group) => {
    const points = days.map((date) => {
      const point = (group.data ?? []).find((entry) => entry.period === date)
      const value = point?.ratio == null ? null : Number(point.ratio)
      return { date, value: Number.isFinite(value) && value >= 0 && value <= 100 ? value : null }
    })
    const complete = points.every((point) => point.value !== null)
    const previous = complete ? points.slice(0, 7).reduce((sum, point) => sum + point.value, 0) / 7 : null
    const recent = complete ? points.slice(7).reduce((sum, point) => sum + point.value, 0) / 7 : null
    return {
      keyword: group.title,
      points, previous, recent,
      changeRate: !data.mock && previous > 0 ? (recent - previous) / previous * 100 : null,
    }
  })
}
