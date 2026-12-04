/** 출처 누락·혼합을 실제 은행 자료로 추정하지 않는다. */
export function financeOriginNotice(origin) {
  return origin?.source === 'DEMO'
    ? `예시 입출금 자료예요. 실제 은행 거래·잔액과 달라요. 미래 날짜의 내역도 예시예요.${origin.demoThrough ? ` ${origin.demoThrough}까지의 자료예요.` : ''}`
    : '등록된 계좌의 입출금 기록이에요.'
}
