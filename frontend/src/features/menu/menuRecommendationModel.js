import { addDays } from './menuModel'

export const RECOMMEND_DIRECTIONS = [
  { value: 'STOCK', label: '남은 재료 먼저 쓰기', description: '매장에 있는 재료를 우선 활용해요.' },
  { value: 'TREND', label: '요즘 뜨는 메뉴', description: '검색 트렌드를 참고해 신메뉴를 찾아요.' },
]

export const MENU_FOCUS_LIMIT = 100
export const MENU_RECOMMEND_TYPES = [
  { value: 'BEVERAGE', label: '음료' },
  { value: 'FOOD', label: '푸드' },
]

/** 기존 focus 계약 안에 방향·메뉴 종류·선택 재료·요청을 담는다. 자르거나 일부 재료를 빼지 않는다. */
export function recommendationFocus(direction, items, prompt = '', trending = [], menuType = 'BEVERAGE') {
  const base = direction === 'STOCK'
    ? `[재료 활용] ${items.map((item) => item.name).join('·')} 우선 활용.`
    : `[검색 트렌드] ${trending.length ? `${trending.join('·')} 참고.` : '최근 검색 관심도를 참고한 신메뉴.'}`
  return `${base} ${menuType === 'FOOD' ? '푸드' : '음료'} 메뉴. 설명에 제조 순서 포함.${prompt.trim() ? ` 요청: ${prompt.trim()}` : ''}`
}

export function recommendationMode(detail) {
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
