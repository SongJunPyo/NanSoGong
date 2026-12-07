const SUGGESTION_STATUS_LABEL = {
  PENDING: '검토 대기', ON_HOLD: '보류', REJECTED: '반려', APPROVED: '승인됨', ACKNOWLEDGED: '확인 완료',
  NEEDS_FIX: '보완 필요', EXPIRED: '만료', SUPERSEDED: '새 버전으로 바뀜',
}

/** 가리키는 제안의 현재 상태. 없는 값은 빈 글, 모르는 값은 서버 코드를 유지한다. */
export const suggestionStatusLabel = (status) => (status ? SUGGESTION_STATUS_LABEL[status] ?? status : '')

/** 범위에서 제외한 세트·콤보 메뉴 제안은 홈·전체 제안·알림·매출 운영 제안에 표시하지 않는다. */
export function isSetSuggestion(suggestion) {
  if (!['MENU', 'COUPON'].includes(suggestion?.suggestionType)) return false
  const names = [suggestion.title, suggestion.payload?.name].filter((value) => typeof value === 'string').join(' ')
  return /세트|셋트|콤보|\b(?:set|combo|bundle)\b/iu.test(names)
    || (suggestion.suggestionType === 'MENU' && Array.isArray(suggestion.payload?.componentNames) && suggestion.payload.componentNames.length > 1)
}
