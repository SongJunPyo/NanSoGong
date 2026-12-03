/** 매출 분석이 참조한 정확한 제안 버전을 연다. 과거 제안을 신메뉴 형식으로 바꾸지 않는다. */
export function menuSuggestionId(value) {
  if (typeof value !== 'string' || !/^[1-9]\d*$/.test(value)) return null
  const id = Number(value)
  return Number.isSafeInteger(id) ? id : null
}

export async function loadMenuSuggestionReview(api, storeId, suggestionId, options) {
  if (!Number.isSafeInteger(suggestionId) || suggestionId <= 0) throw new Error('메뉴 추천 번호가 올바르지 않아요.')
  const suggestion = await api.getSuggestion(storeId, suggestionId, options)
  if (suggestion?.suggestionId !== suggestionId || suggestion.suggestionType !== 'MENU') {
    throw new Error('해당 메뉴 추천을 찾을 수 없어요.')
  }
  return suggestion
}

export function menuSuggestionReviewTarget(suggestion, storeId) {
  if (suggestion.workflowKey === `new-menu:store:${storeId}`) return { kind: 'NEW' }
  const menuId = menuSuggestionId(/^menu-improve:menu:(\d+)$/.exec(suggestion.workflowKey)?.[1])
  return menuId ? { kind: 'IMPROVE', menuId } : { kind: 'SAVED' }
}

/** 검토 창을 닫을 때 다른 검색 조건은 남긴다. 같은 번호가 여러 번 붙었어도 모두 지운다. */
export function withoutMenuSuggestion(searchParams) {
  const next = new URLSearchParams(searchParams)
  next.delete('suggestionId')
  return next
}
