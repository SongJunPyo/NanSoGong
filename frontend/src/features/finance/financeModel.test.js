import test from 'node:test'
import assert from 'node:assert/strict'
import { getFinancePreview } from '../../api/finance-server.js'
import { financeCalendarAmount, financeCalendarDateLabel, financeCalendarEntry, financePointIndex, financeProjection, formatFinanceAmount, formatFinanceDate } from './financeModel.js'

test('고정 예시의 기준일과 대상 날짜를 연도까지 명확히 표시한다', async () => {
  const week = financeProjection(await getFinancePreview(7))
  const month = financeProjection(await getFinancePreview(30))
  assert.equal(formatFinanceDate('2026-12-02'), '2026년 12월 2일')
  assert.equal(formatFinanceDate(week.points.at(-1).date), '2026년 12월 9일')
  assert.equal(formatFinanceDate(month.points.at(-1).date), '2027년 1월 1일')
})

test('그래프 위치를 가장 가까운 날짜로 맞추고 양끝 밖은 범위 안에 둔다', () => {
  assert.equal(financePointIndex(3 / 7, 8), 3)
  assert.equal(financePointIndex(0.5, 31), 15)
  assert.equal(financePointIndex(-1, 8), 0)
  assert.equal(financePointIndex(2, 8), 7)
  assert.equal(financePointIndex(0.5, 1), 0)
  assert.equal(financePointIndex(0.5, 0), null)
  assert.equal(financePointIndex(Number.NaN, 8), 0)
})

test('7일 예시의 정산·지출·잔액과 부족 시점이 서로 일치한다', async () => {
  const preview = await getFinancePreview(7)
  const result = financeProjection(preview)
  assert.equal(preview.source, 'MOCK')
  assert.equal(result.settlement, 2400000)
  assert.equal(result.expense, 4100000)
  assert.equal(result.finalBalance, 1500000)
  assert.equal(result.finalBalance, preview.openingBalance + result.settlement - result.expense)
  assert.equal(result.lowest.date, '2026-12-05')
  assert.equal(result.lowest.balance, 800000)
  assert.equal(result.shortfall, 200000)
})

test('30일 전환은 기간·예정 내역·합계가 함께 바뀐다', async () => {
  const preview = await getFinancePreview(30)
  const result = financeProjection(preview)
  assert.equal(preview.entries.length, 30)
  assert.equal(result.points.length, 31)
  assert.equal(result.points.at(-1).date, '2027-01-01')
  assert.equal(result.finalBalance, 2400000)
  assert.equal(result.settlement, 10450000)
  assert.equal(result.expense, 11250000)
})

test('예시의 날짜는 중복·누락 없이 하루씩 이어진다', async () => {
  for (const days of [7, 30]) {
    const result = financeProjection(await getFinancePreview(days))
    for (let i = 1; i < result.points.length; i++) {
      assert.equal(Date.parse(result.points[i].date) - Date.parse(result.points[i - 1].date), 86400000)
    }
  }
})

test('음수 잔액과 기준 이상인 예시는 부족 금액을 올바르게 구분한다', () => {
  const base = { asOfDate: '2026-12-02', openingBalance: 1000000, operatingMinimum: 1000000 }
  const negative = financeProjection({ ...base, entries: [{ date: '2026-12-03', settlement: 0, expense: 1200000 }] })
  assert.equal(negative.finalBalance, -200000)
  assert.equal(negative.shortfall, 1200000)
  const enough = financeProjection({ ...base, entries: [{ date: '2026-12-03', settlement: 200000, expense: 0 }] })
  assert.equal(enough.shortfall, 0)
  const equal = financeProjection({ ...base, entries: [{ date: '2026-12-03', settlement: 200000, expense: 200000 }] })
  assert.equal(equal.lowest.balance, base.operatingMinimum)
  assert.equal(equal.shortfall, 0)
})

test('표시 금액은 0·음수·소액·미확보를 구분한다', () => {
  assert.equal(formatFinanceAmount(1500000), '150만원')
  assert.equal(formatFinanceAmount(2400000, true), '+240만원')
  assert.equal(formatFinanceAmount(-4100000), '−410만원')
  assert.equal(formatFinanceAmount(0), '0원')
  assert.equal(formatFinanceAmount(1234), '1,234원')
  assert.equal(formatFinanceAmount(null), '—')
})

test('좁은 달력 금액: 원 단위 소액과 실제 0·미수신을 구분하고 큰 금액의 긴 소수는 반올림한다', () => {
  assert.equal(financeCalendarAmount(1051029, 'IN'), '+105만')
  assert.equal(financeCalendarAmount(306640, 'OUT'), '−31만')
  assert.equal(financeCalendarAmount(2800000, 'OUT'), '−280만')
  assert.equal(financeCalendarAmount(99999, 'IN'), '+99,999')
  assert.equal(financeCalendarAmount(100000, 'IN'), '+10만')
  assert.equal(financeCalendarAmount(104999, 'IN'), '+10만')
  assert.equal(financeCalendarAmount(105000, 'IN'), '+11만')
  assert.equal(financeCalendarAmount(9999, 'IN'), '+9,999')
  assert.equal(financeCalendarAmount(1, 'OUT'), '−1')
  assert.equal(financeCalendarAmount(105000000, 'IN'), '+1.1억')
  assert.equal(financeCalendarAmount(0, 'IN'), '0')
  for (const value of [null, undefined, NaN, Infinity, -1, '', ' ', '100000', true, false, [], {}]) assert.equal(financeCalendarAmount(value, 'IN'), '—')
})

test('달력의 반올림이 다음 단위에 닿으면 올리고 큰 금액도 숫자와 단위를 짧게 유지한다', () => {
  assert.equal(financeCalendarAmount(99994999, 'IN'), '+9999만')
  assert.equal(financeCalendarAmount(99995000, 'IN'), '+1억')
  assert.equal(financeCalendarAmount(99995000, 'OUT'), '−1억')
  assert.equal(financeCalendarAmount(100000000, 'IN'), '+1억')
  assert.equal(financeCalendarAmount(999949999999, 'IN'), '+9999억')
  assert.equal(financeCalendarAmount(999950000000, 'IN'), '+1조')
  assert.equal(financeCalendarAmount(9999500000000000, 'IN'), '+1경')
  for (const amount of [100000, 99994999, 100000000, 105000000, 999949999999, 1000000000000, Number.MAX_SAFE_INTEGER, 100000000000000000]) {
    for (const direction of ['IN', 'OUT']) assert.ok(financeCalendarAmount(amount, direction).length <= 6)
  }
})

test('지원하지 않는 기간은 거절하고 예시 객체는 조회마다 분리한다', async () => {
  await assert.rejects(getFinancePreview(14), /7일 또는 30일/)
  const first = await getFinancePreview(7)
  first.entries[0].settlement = 0
  const second = await getFinancePreview(7)
  assert.equal(second.entries[0].settlement, 700000)
})

test('날짜 요약은 정산·예상 입금·지출 계획을 표시하되 입출금 기록과 중복 합산하지 않는다', () => {
  const record = { inAmount: 100000, outAmount: 20000, netAmount: 80000 }
  assert.deepEqual(financeCalendarEntry(record, { settlement: 12000, estimatedReceipt: 3000, expense: 5000 }), { kind: 'PLAN', inAmount: 15000, outAmount: 5000, netAmount: 10000, incomplete: false })
  assert.deepEqual(financeCalendarEntry(record), { kind: 'RECORD', ...record, incomplete: false })
  assert.equal(financeCalendarEntry(null, { settlement: 0.1, estimatedReceipt: 0.2, expense: 0 }).netAmount, 0.3)
})

test('미수신·예측 누락은 0원 순흐름으로 바꾸지 않고 실제 0과 구분한다', () => {
  assert.deepEqual(financeCalendarEntry({ inAmount: null, outAmount: null, netAmount: null }), { kind: 'UNKNOWN', inAmount: null, outAmount: null, netAmount: null, incomplete: true })
  const partial = financeCalendarEntry(null, { settlement: 12000, estimatedReceipt: null, expense: 1000 })
  assert.equal(partial.inAmount, 12000)
  assert.equal(partial.netAmount, null)
  assert.equal(partial.incomplete, true)
  assert.equal(financeCalendarEntry(null, { settlement: 0, estimatedReceipt: 0, expense: 0 }).netAmount, 0)
  assert.equal(financeCalendarEntry({ inAmount: '100', outAmount: 0, netAmount: 100 }).kind, 'UNKNOWN')
})

test('선택 날짜의 요일과 오늘 표시는 실제 날짜를 사용한다', () => {
  assert.equal(financeCalendarDateLabel('2026-12-04', '2026-12-04'), '12월 4일 (금) · 오늘')
  assert.equal(financeCalendarDateLabel('2027-01-01', '2026-12-04'), '1월 1일 (금)')
})
