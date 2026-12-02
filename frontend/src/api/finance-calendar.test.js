import test from 'node:test'
import assert from 'node:assert/strict'
import { getFinanceCalendar } from './finance.js'
import { cashflowMonthCells, shiftCashflowMonth } from '../utils/cashflow.js'
import { financeCalendarAmount } from '../features/finance/financeModel.js'

test('시연 캘린더 월 이동 → 날짜 선택 → 원 단위 내역과 입출금 합계 확인', async () => {
  const december = await getFinanceCalendar('2026-12')
  assert.equal(december.source, 'MOCK')
  const rentDay = december.days.find((day) => day.date === '2026-12-05')
  assert.ok(cashflowMonthCells(december.month).includes(rentDay.date))
  assert.equal(rentDay.outAmount, 1800000)
  assert.ok(rentDay.transactions.some((item) => item.description === '월세 예시' && item.amount === 1800000))
  assert.ok(rentDay.inAmount > 0) // 같은 날의 입·출금을 서로 상쇄하지 않는다.
  for (const day of december.days) {
    assert.equal(day.inAmount, day.transactions.filter((item) => item.direction === 'IN').reduce((sum, item) => sum + item.amount, 0))
    assert.equal(day.outAmount, day.transactions.filter((item) => item.direction === 'OUT').reduce((sum, item) => sum + item.amount, 0))
  }
  const november = await getFinanceCalendar(shiftCashflowMonth(december.month, -1))
  assert.equal(november.days.length, 30)
  assert.ok(november.days.every((day) => day.date.startsWith('2026-11-')))
  assert.equal((await getFinanceCalendar(shiftCashflowMonth(december.month, 1))).days[0].date, '2027-01-01')
})

test('윤년·거래 없는 날·독립된 재조회와 잘못된 월을 처리한다', async () => {
  assert.equal((await getFinanceCalendar('2028-02')).days.length, 29)
  assert.equal((await getFinanceCalendar('2027-02')).days.length, 28)
  const one = await getFinanceCalendar('2026-12')
  const empty = one.days.find((day) => day.date === '2026-12-07')
  assert.deepEqual([empty.inAmount, empty.outAmount, empty.transactions.length], [0, 0, 0])
  one.days[0].transactions[0].amount = 1
  assert.notEqual((await getFinanceCalendar('2026-12')).days[0].transactions[0].amount, 1)
  for (const month of ['2026-13', '2026-2', '1899-12', '2101-01', null]) {
    await assert.rejects(getFinanceCalendar(month), RangeError)
  }
})

test('달력 부호와 큰 금액 축약은 입출금의 의미를 유지한다', () => {
  assert.equal(financeCalendarAmount(12000, 'OUT'), '−12,000')
  assert.equal(financeCalendarAmount(10000, 'IN'), '+10,000')
  assert.equal(financeCalendarAmount(1800000, 'OUT'), '−180만')
})
