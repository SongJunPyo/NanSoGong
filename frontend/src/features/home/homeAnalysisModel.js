import { suggestionStatusLabel } from '../../utils/suggestion.js'

export const HOME_PREVIEW_CATEGORIES = [
  { type: 'PURCHASE', label: '발주', to: '/orders/recommendation' },
  { type: 'MENU', label: '메뉴', to: '/menu/recommendations' },
  { type: 'COUPON', label: '쿠폰', to: '/benefits' },
  { type: 'FINANCE', label: '금융', to: '/finance/funds' },
]
export const HOME_PREVIEW_LIMIT = 3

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

/** 서버에 저장된 실제 제안만 서버 순서대로 표시한다. */
export function homePreviewTasks(suggestions) {
  return (suggestions?.content ?? []).filter((suggestion) => ['PURCHASE', 'COUPON', 'MENU'].includes(suggestion.suggestionType)).slice(0, HOME_PREVIEW_LIMIT).map((suggestion) => ({
    type: suggestion.suggestionType, title: suggestion.title, urgency: suggestion.urgency,
    suggestionId: suggestion.suggestionId, suggestionStatus: suggestion.status,
  }))
}

/** SHORTAGE로 조회한 첫 두 이름과 서버 전체 건수만 사용한다. */
export function homeShortageSummary(page) {
  if (!page?.totalElements || !page.content?.length) return ''
  const names = page.content.slice(0, 2).map((item) => item.name).join(', ')
  const remaining = page.totalElements - Math.min(2, page.content.length)
  return `${names}${remaining > 0 ? ` 외 ${remaining}개` : ''} 부족`
}
