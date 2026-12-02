// API 계층의 고정 시연 예시다. 화면에 기준일을 표시하며 실제 금융 데이터로 쓰지 않는다.
const FIRST_WEEK = [
  ['2026-12-03', 700000, 200000],
  ['2026-12-04', 400000, 1000000],
  ['2026-12-05', 200000, 2500000],
  ['2026-12-06', 300000, 100000],
  ['2026-12-07', 300000, 100000],
  ['2026-12-08', 300000, 100000],
  ['2026-12-09', 200000, 100000],
]

const REST_OF_MONTH = Array.from({ length: 23 }, (_, index) => {
  const date = new Date(Date.UTC(2026, 11, 10 + index)).toISOString().slice(0, 10)
  return [date, 350000, date === '2026-12-30' ? 1650000 : 250000]
})

export function financePreview(days) {
  return {
    source: 'MOCK',
    asOfDate: '2026-12-02',
    days,
    openingBalance: 3200000,
    operatingMinimum: 1000000,
    entries: (days === 7 ? FIRST_WEEK : [...FIRST_WEEK, ...REST_OF_MONTH])
      .map(([date, settlement, expense]) => ({ date, settlement, expense })),
  }
}

/** 월 이동을 검토하기 위한 합성 입출금이다. 실제 CODEF 응답이나 매장 거래가 아니다. */
export function financeCalendar(month) {
  const start = new Date(`${month}-01T00:00:00Z`)
  const end = new Date(start)
  end.setUTCMonth(end.getUTCMonth() + 1, 0)
  return {
    source: 'MOCK', month,
    days: Array.from({ length: end.getUTCDate() }, (_, index) => {
      const day = index + 1
      const date = `${month}-${String(day).padStart(2, '0')}`
      const transactions = []
      const add = (direction, amount, description) => transactions.push({ id: `${date}-${transactions.length}`, direction, amount, description })
      if (day % 7 !== 0) add('IN', 48000 + day % 5 * 12000, '카드 매출 정산 예시')
      if (day % 3 === 0) add('OUT', 12000 + day % 4 * 7000, '재료 구매 예시')
      if (day === 5) add('OUT', 1800000, '월세 예시')
      if (day === 10) add('OUT', 2100000, '인건비 예시')
      if (day === 25) add('OUT', 120000, '공과금 예시')
      return {
        date, transactions,
        inAmount: transactions.filter((item) => item.direction === 'IN').reduce((sum, item) => sum + item.amount, 0),
        outAmount: transactions.filter((item) => item.direction === 'OUT').reduce((sum, item) => sum + item.amount, 0),
      }
    }),
  }
}
