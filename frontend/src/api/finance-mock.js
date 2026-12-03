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
