import { isSetSuggestion, suggestionStatusLabel } from '../../utils/suggestion.js'

export const HOME_PREVIEW_CATEGORIES = [
  { type: 'PURCHASE', label: '발주', to: '/orders/recommendation' },
  { type: 'MENU', label: '메뉴', to: '/menu/recommendations' },
  { type: 'COUPON', label: '쿠폰', to: '/benefits' },
  { type: 'FINANCE', label: '금융', to: '/finance/funds' },
]
export const HOME_PREVIEW_LIMIT = HOME_PREVIEW_CATEGORIES.length

export const SUGGESTION_TYPE_LABEL = { PURCHASE: '발주', COUPON: '쿠폰', MENU: '메뉴' }
export const labelOf = (labels, code) => (code ? labels[code] ?? code : '')

/** 제안을 검토할 화면. 승인 · 실행은 각 화면에서 한다. */
export function suggestionLink(type, suggestionId) {
  if (!suggestionId) return null
  if (type === 'COUPON') return `/promotions/${encodeURIComponent(suggestionId)}`
  if (type === 'PURCHASE') return '/orders/recommendation'
  if (type === 'MENU') return `/menu/recommendations?suggestionId=${encodeURIComponent(suggestionId)}`
  return null
}

export const statusText = (status) => suggestionStatusLabel(status)

/** 발주는 실제 부족 재고를 우선하고, 나머지는 서버 첫 제안·자금 화면으로 연결한다. */
export function homePreviewTasks(suggestions, shortages) {
  const available = (suggestions?.content ?? []).filter((suggestion) => !isSetSuggestion(suggestion))
  const shortageTitle = homeShortageSummary(shortages)
  return HOME_PREVIEW_CATEGORIES.map((category) => {
    if (category.type === 'PURCHASE' && shortageTitle) {
      return { ...category, title: shortageTitle, urgency: 'URGENT', isShortage: true, to: '/inventory?status=SHORTAGE' }
    }
    const suggestion = available.find((item) => item.suggestionType === category.type)
    return {
      ...category, title: suggestion?.title, urgency: suggestion?.urgency,
      suggestionId: suggestion?.suggestionId, suggestionStatus: suggestion?.status,
      to: suggestionLink(category.type, suggestion?.suggestionId) ?? category.to,
    }
  })
}

/** SHORTAGE로 조회한 첫 두 이름과 서버 전체 건수만 사용한다. */
export function homeShortageSummary(page) {
  if (!page?.totalElements || !page.content?.length) return ''
  const names = page.content.slice(0, 2).map((item) => item.name).join(', ')
  const remaining = page.totalElements - Math.min(2, page.content.length)
  return `${names}${remaining > 0 ? ` 외 ${remaining}개` : ''} 부족`
}
