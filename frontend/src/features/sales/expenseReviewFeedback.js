/** 같은 화면의 저장 잠금은 공유하고 결과 안내만 요청한 카드/패널에 붙인다. */
export const expenseReviewTarget = (command) => command.bankId != null ? `bank:${command.bankId}`
  : command.id != null ? `expense:${command.id}` : null

export function expenseReviewError(error) {
  const message = error?.message || '저장하지 못했어요. 다시 시도해 주세요.'
  const status = Number(error?.status)
  // 명확한 요청 거절(검증·권한·충돌 등)에는 저장 여부가 불확실하다고 안내하지 않는다.
  return status >= 400 && status < 500 && status !== 408 ? message
    : `${message} 저장 여부가 불확실하면 새로고침으로 확인해 주세요.`
}
