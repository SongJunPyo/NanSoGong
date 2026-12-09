import test from 'node:test'
import assert from 'node:assert/strict'
import { createFinanceDemoSession } from './financeDemoSession.js'
import { financeDemoSaveEntry, financeDemoTotals, financeMergeEntries, financeWeekEntries } from './financeDemo.js'

// 서버 자금 계획에서 온 일정 하나 (12-10 월세)
const server = [{ id: 'expense-1', date: '2026-12-10', name: '월세', amount: 1200000, direction: 'OUT', source: 'EXPENSE', accountId: 'operating' }]
const weekOut = (state) => financeDemoTotals(financeWeekEntries(financeMergeEntries(server, state.overrides, state.includedIds), '2026-12-07')).OUT

test('자금현황에서 추가한 일정과 계좌 선택을 캘린더에서도 읽고 수정·삭제 후 합계를 함께 바꾼다', () => {
  const store = createFinanceDemoSession('2026-12-07')
  const input = { name: '추가 원두', date: '2026-12-08', amount: '150000', direction: 'OUT', accountId: 'operating' }
  store.getState().saveEntry(financeDemoSaveEntry(input, '2026-12-07'))
  const calendarState = store.getState()
  const entry = financeMergeEntries(server, calendarState.overrides, calendarState.includedIds).find((row) => row.name === input.name)
  assert.equal(calendarState.selected, input.date)
  assert.equal(entry.amount, 150000)
  assert.equal(weekOut(calendarState), 1350000)
  calendarState.saveEntry({ ...entry, amount: 180000 })
  assert.equal(Object.keys(store.getState().overrides).length, 1)
  assert.equal(weekOut(store.getState()), 1380000)
  store.getState().update('includedIds', ['sales'])
  assert.equal(weekOut(store.getState()), 0)
  store.getState().removeEntry(entry.id)
  assert.deepEqual(store.getState().overrides, {})
  const otherScope = createFinanceDemoSession('2026-12-08').getState()
  assert.equal(otherScope.includedIds.length, 2)
  assert.deepEqual(otherScope.overrides, {})
})
