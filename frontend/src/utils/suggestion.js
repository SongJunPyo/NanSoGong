const SUGGESTION_STATUS_LABEL = {
  PENDING: '검토 대기', ON_HOLD: '보류', REJECTED: '반려', APPROVED: '승인됨', ACKNOWLEDGED: '확인 완료',
  NEEDS_FIX: '보완 필요', EXPIRED: '만료', SUPERSEDED: '새 버전으로 바뀜',
}

/** 가리키는 제안의 현재 상태. 없는 값은 빈 글, 모르는 값은 서버 코드를 유지한다. */
export const suggestionStatusLabel = (status) => (status ? SUGGESTION_STATUS_LABEL[status] ?? status : '')
