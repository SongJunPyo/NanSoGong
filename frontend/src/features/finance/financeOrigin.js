/** 출처 누락·혼합을 실제 은행 자료로 추정하지 않는다. */
export function financeOriginNotice(origin) {
  return origin?.source === 'DEMO'
    ? `시연 입출금 데이터예요. 미래 날짜도 예시이며 실제 은행 거래·잔액이 아니에요.${origin.demoThrough ? ` 시연 기간 끝: ${origin.demoThrough}` : ''}`
    : '서버 저장 기록이에요. 실제 은행 자동 수집 여부를 확인하지 못했어요.'
}
