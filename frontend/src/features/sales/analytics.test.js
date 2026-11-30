import assert from 'node:assert/strict'
import test from 'node:test'
import { aggregateSales, previousMonth } from './analytics.js'
import { salesAnalytics, salesSummary } from './mock.js'

test('일별·시간별 예시는 기존 월 누적 매출과 주문 합계를 보존한다', () => {
  const result = aggregateSales(salesAnalytics.days, salesAnalytics.defaultRange)
  assert.equal(result.amount, salesSummary.month.amount)
  assert.equal(result.orders, salesSummary.month.orders)
  assert.equal(result.average, salesSummary.month.avg)
  for (const day of result.days) {
    assert.equal(day.hours.reduce((sum, hour) => sum + hour.amount, 0), day.amount)
    assert.equal(day.hours.reduce((sum, hour) => sum + hour.orders, 0), day.orders)
  }
})

test('양 끝 날짜를 포함하고 미수신일을 평균의 분모에서 제외한다', () => {
  const records = [
    { date: '2026-11-01', amount: 1000, orders: 2, hours: [{ hour: 8, amount: 1000, orders: 2 }] },
    { date: '2026-11-03', amount: 3000, orders: 6, hours: [{ hour: 8, amount: 3000, orders: 6 }] },
    { date: '2026-11-04', amount: 9000, orders: 9, hours: [{ hour: 8, amount: 9000, orders: 9 }] },
  ]
  const result = aggregateSales(records, { from: '2026-11-01', to: '2026-11-03' })
  assert.equal(result.days.length, 2)
  assert.equal(result.amount, 4000)
  assert.equal(result.orders, 8)
  assert.equal(result.hours[0].amount, 2000)
  assert.equal(result.hours[0].orders, 4)
  const single = aggregateSales(records, { from: '2026-11-03', to: '2026-11-03' })
  assert.equal(single.amount, 3000)
  assert.equal(single.hours[0].amount, 3000)
})

test('자료 없는 기간과 주문 0건을 안전하게 처리한다', () => {
  const empty = aggregateSales(salesAnalytics.days, { from: '2026-12-01', to: '2026-12-31' })
  assert.equal(empty.days.length, 0)
  assert.equal(empty.average, 0)
  assert.ok(empty.hours.every((hour) => hour.amount === 0 && hour.orders === 0))
  const zero = aggregateSales([{ date: '2026-11-01', amount: 0, orders: 0, hours: [] }], salesAnalytics.defaultRange)
  assert.equal(zero.days.length, 1)
  assert.equal(zero.average, 0)
})

test('전월 비교는 연도 경계와 윤년·월말을 올바르게 계산한다', () => {
  assert.equal(previousMonth('2026-01-31'), '2025-12-31')
  assert.equal(previousMonth('2026-03-31'), '2026-02-28')
  assert.equal(previousMonth('2024-03-31'), '2024-02-29')
})

test('매출 추이 그래프는 날짜 사이를 곧은 선으로 잇는다 (곡선 없음)', async () => {
  const { lineSalesPath } = await import('./analytics.js')
  const path = lineSalesPath([{ x: 0, y: 10 }, { x: 50, y: 30 }, { x: 100, y: 5 }])
  assert.equal(path, 'M 0 10 L 50 30 L 100 5')
  assert.ok(!/[CQS]/.test(path))
})

test('월말 예상 매출은 같은 요일 평균으로 남은 날을 채우고 실제 + 예상 = 합계', async () => {
  const { forecastMonthEnd } = await import('./analytics.js')
  // 11.01(일) ~ 11.14, 일요일 100 · 그 밖의 날 200
  const days = Array.from({ length: 14 }, (_, i) => {
    const date = `2026-11-${String(i + 1).padStart(2, '0')}`
    return { date, amount: new Date(date + 'T12:00:00Z').getUTCDay() === 0 ? 100 : 200 }
  })
  const r = forecastMonthEnd(days, '2026-11-16')
  assert.deepEqual(r.forecast.map((d) => [d.date, d.amount]), [['2026-11-15', 100], ['2026-11-16', 200]]) // 15일은 일요일
  assert.equal(r.total, r.actualTotal + r.forecastTotal)
  assert.ok(r.forecast.every((d) => d.lower <= d.amount && d.amount <= d.upper))
})

test('원인 분석 근거: 지난달 대비 증감 · 가장 약한 요일 · 인건비 비율', async () => {
  const { salesInsights } = await import('./analytics.js')
  const days = [{ date: '2026-11-02', amount: 300 }, { date: '2026-11-03', amount: 100 }] // 월 · 화
  const r = salesInsights({ days, comparisonDays: [{ amount: 200 }, { amount: 200 }], costs: [{ title: '인건비', value: '1,000원' }, { title: '임대료', value: '500원' }], revenue: 4000 })
  assert.equal(r.change, 0)
  assert.equal(r.weakest.label, '화')
  assert.equal(r.laborRatio, 25)
  assert.equal(r.fixedRatio, 37.5)
})

test('예상 매출 곡선은 점을 지나고, 꼭짓점에서 값보다 튀어나가지 않는다', async () => {
  const { curveSalesPath } = await import('./analytics.js')
  const path = curveSalesPath([{ x: 0, y: 10 }, { x: 10, y: 30 }, { x: 20, y: 5 }])
  assert.ok(path.startsWith('M 0 10') && path.includes(' C '))
  // 꼭짓점(10, 30)의 양쪽 조절점 y 는 30 그대로 (기울기 0) → 30 위로 넘지 않는다
  const nums = path.match(/-?[\d.]+/g).map(Number)
  const controlYs = [nums[3], nums[5], nums[9], nums[11]] // 두 구간의 조절점 y
  assert.ok(controlYs.every((v) => v <= 30 && v >= 5))
  assert.equal(curveSalesPath([{ x: 0, y: 1 }]), 'M 0 1')
})

test('그래프에서 누른 위치는 그릴 때와 같은 기준으로 날짜를 고른다 (왼쪽 여백 포함)', async () => {
  const { indexAtX } = await import('./analytics.js')
  // 첫 점 x = 54(세로축 44 + 여백 10), 간격 9px (휴대폰), 30일
  const g = { start: 54, step: 9, count: 30 }
  assert.equal(indexAtX(54, g), 0)        // 11.1 점을 누르면 11.1
  assert.equal(indexAtX(54 + 9 * 5, g), 5)
  assert.equal(indexAtX(58, g), 0)        // 반 칸이 안 되면 그대로
  assert.equal(indexAtX(0, g), 0)
  assert.equal(indexAtX(9999, g), 29)
})
