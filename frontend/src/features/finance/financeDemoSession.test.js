import test from 'node:test'
import assert from 'node:assert/strict'
import { createFinanceDemoSession } from './financeDemoSession.js'
import { financeDemoMonthEntries, financeDemoSaveEntry, financeDemoTotals, financeDemoWeekEntries } from './financeDemo.js'

test('자금현황에서 추가한 일정과 계좌 선택을 캘린더에서도 읽고 수정·삭제 후 합계를 함께 바꾼다', () => {
  const store = createFinanceDemoSession('2026-12-07')
  const input = { name: '추가 원두', date: '2026-12-08', amount: '150000', direction: 'OUT', accountId: 'operating' }
  store.getState().saveEntry(financeDemoSaveEntry(input, '2026-12-07'))
  const calendarState = store.getState()
  const entry = financeDemoMonthEntries(calendarState.month, calendarState.overrides).find((row) => row.name === input.name)
  assert.equal(calendarState.selected, input.date)
  assert.equal(entry.amount, 150000)
  assert.equal(financeDemoTotals(financeDemoWeekEntries('2026-12-07', calendarState.overrides, calendarState.includedIds)).OUT, 930000)
  calendarState.saveEntry({ ...entry, amount: 180000 })
  assert.equal(Object.keys(store.getState().overrides).length, 1)
  assert.equal(financeDemoTotals(financeDemoWeekEntries('2026-12-07', store.getState().overrides, calendarState.includedIds)).OUT, 960000)
  store.getState().update('includedIds', ['sales'])
  assert.equal(financeDemoTotals(financeDemoWeekEntries('2026-12-07', store.getState().overrides, store.getState().includedIds)).OUT, 0)
  store.getState().removeEntry(entry.id)
  assert.deepEqual(store.getState().overrides, {})
  const otherScope = createFinanceDemoSession('2026-12-08').getState()
  assert.equal(otherScope.includedIds.length, 2)
  assert.deepEqual(otherScope.overrides, {})
})
