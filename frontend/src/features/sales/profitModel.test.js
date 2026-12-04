import assert from 'node:assert/strict'
import test from 'node:test'
import {
  categoryRoundingDiffers, costCompositionRows, rangeCrossesYear, costMissingItems, expenseLineSub, formatProfitPercent, formatProfitWon, profitRateNote, unconfirmedByMonth,
} from './profitModel.js'

test('확인 불가(null)는 0원 · 0% 가 아니고, 손실은 음수로 보여 준다', () => {
  assert.equal(formatProfitWon(null), '확인 불가')
  assert.equal(formatProfitWon(0), '0원')
  assert.equal(formatProfitWon(-12850), '−12,850원')
  assert.equal(formatProfitWon(1234567), '1,234,567원')
  assert.equal(formatProfitPercent(null), '—')
  assert.equal(formatProfitPercent(0), '0.0%')
  assert.equal(formatProfitPercent(-85.7), '−85.7%')
  assert.equal(formatProfitPercent(36.7), '36.7%')
})

test('이익률이 없으면 상태에 맞는 이유를 보여 준다', () => {
  assert.equal(profitRateNote({ status: 'CONFIRMED', profitRate: 12.3 }), '')
  assert.match(profitRateNote({ status: 'EXPENSES_UNCONFIRMED', profitRate: null }), /확인하지 않은 비용/)
  assert.match(profitRateNote({ status: 'UNAVAILABLE', profitRate: null }), /확인할 수 없어/)
  assert.match(profitRateNote({ status: 'CONFIRMED', profitRate: null }), /매출이 없어/)
})

test('원가 미확인 사유는 0건을 빼고 정해진 순서로', () => {
  assert.deepEqual(costMissingItems({ NO_LEDGER: 0, NEEDS_FIX: 66, NOT_DEDUCTED: 2 }).map((r) => [r.reason, r.count]),
    [['NOT_DEDUCTED', 2], ['NEEDS_FIX', 66]])
  assert.deepEqual(costMissingItems(undefined), [])
})

test('미확인 비용 항목은 달별로 묶고 분류 순서를 지킨다', () => {
  const rows = unconfirmedByMonth([
    { month: '2026-11-01', category: 'UTILITY' }, { month: '2026-11-01', category: 'RENT' }, { month: '2026-12-01', category: 'FEE' },
  ])
  assert.deepEqual(rows, [
    { month: '2026-11', label: '11월', categories: '임대료 · 공과금' },
    { month: '2026-12', label: '12월', categories: '수수료' },
  ])
})

test('비용 구성은 재료 · 포장재 원가 다음에 운영 비용 5분류, 원가를 모르면 미확인', () => {
  const costs = {
    material: { amount: null, share: null },
    categories: [{ category: 'RENT', amount: 20000, share: null, confirmed: true }, { category: 'FEE', amount: 0, share: null, confirmed: false }],
  }
  const rows = costCompositionRows(costs)
  assert.deepEqual(rows.map((r) => [r.key, r.label, r.confirmed]), [['MATERIAL', '재료 · 포장재 원가', false], ['RENT', '임대료', true], ['FEE', '수수료', false]])
  assert.deepEqual(costCompositionRows(undefined), [])
})

test('반영된 비용 설명: 하루짜리는 날짜 하나, 코드는 한글로', () => {
  const date = (d) => d.slice(5).replace('-', '.')
  assert.equal(expenseLineSub({ periodStart: '2026-11-01', periodEnd: '2026-11-30', allocation: 'EVEN', source: 'MANUAL' }, date), '11.01 – 11.30 · 기간 균등 배분 · 직접 입력')
  assert.equal(expenseLineSub({ periodStart: '2026-11-05', periodEnd: '2026-11-05', allocation: 'ON_DATE', source: 'BANK' }, date), '11.05 · 발생일 반영 · 금융 연동')
})

test('분류별 반올림 합이 운영 비용 합계와 다르면 안내한다 (11.1: 334,244 vs 334,243)', () => {
  const cats = [116667, 200000, 1100, 16477, 0].map((amount) => ({ amount }))
  assert.equal(categoryRoundingDiffers({ operatingCost: 334243, categories: cats }), true)
  assert.equal(categoryRoundingDiffers({ operatingCost: 334244, categories: cats }), false)
  assert.equal(categoryRoundingDiffers({ operatingCost: null, categories: cats }), false)
})

test('해를 넘는 조회 기간이면 미확인 달 · 비용 날짜에 연도를 붙인다 (PR #190 리뷰)', () => {
  const crossing = { from: '2025-12-01', to: '2026-12-01' }
  const sameYear = { from: '2026-11-01', to: '2026-11-30' }
  assert.equal(rangeCrossesYear(crossing), true)
  assert.equal(rangeCrossesYear(sameYear), false)
  assert.equal(rangeCrossesYear(undefined), false)

  const unconfirmed = [{ month: '2025-12-01', category: 'RENT' }, { month: '2026-12-01', category: 'RENT' }]
  assert.deepEqual(unconfirmedByMonth(unconfirmed, crossing).map((m) => m.label), ['2025년 12월', '2026년 12월'])
  assert.deepEqual(unconfirmedByMonth([{ month: '2026-11-01', category: 'RENT' }], sameYear).map((m) => m.label), ['11월'])

  const date = (d, year = false) => `${year ? `${d.slice(0, 4)}.` : ''}${Number(d.slice(5, 7))}.${Number(d.slice(8, 10))}`
  const dec = { periodStart: '2025-12-01', periodEnd: '2025-12-01', allocation: 'ON_DATE', source: 'MANUAL' }
  assert.equal(expenseLineSub(dec, date, crossing), '2025.12.1 · 발생일 반영 · 직접 입력')
  // 조회 기간은 한 해여도, 비용 적용 기간이 다른 해에 걸치면 연도를 붙인다
  const spanning = { periodStart: '2025-12-15', periodEnd: '2026-01-14', allocation: 'EVEN', source: 'BANK' }
  assert.equal(expenseLineSub(spanning, date, { from: '2026-01-01', to: '2026-01-31' }), '2025.12.15 – 2026.1.14 · 기간 균등 배분 · 금융 연동')
  // 같은 해 안이면 지금처럼 짧게
  assert.equal(expenseLineSub({ ...dec, periodStart: '2026-11-05', periodEnd: '2026-11-05' }, date, sameYear), '11.5 · 발생일 반영 · 직접 입력')
})
