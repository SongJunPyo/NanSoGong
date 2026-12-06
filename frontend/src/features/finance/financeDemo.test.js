import test from 'node:test'
import { financeDemoOutlook } from './financeDemo.js'
import assert from 'node:assert/strict'
import { FINANCE_DEMO_ACCOUNTS, financeDemoAddDays, financeDemoMonthEntries, financeDemoSaveEntry, financeDemoTotals, financeDemoWeekEntries } from './financeDemo.js'

const today = '2026-12-07'
const accountIds = FINANCE_DEMO_ACCOUNTS.map((account) => account.id)
const input = { name: '추가 원두 대금', date: '2026-12-08', amount: '150,000', direction: 'OUT', accountId: 'operating' }

test('데모 일정 추가 → 주간 합계·날짜 내역 반영 → 초기화는 원본을 바꾸지 않는다', () => {
  const original = financeDemoMonthEntries('2026-12')
  const before = financeDemoTotals(financeDemoWeekEntries(today, {}, accountIds))
  const added = financeDemoSaveEntry(input, today, 'manual-1')
  const overrides = { [added.id]: added }
  const calendar = financeDemoMonthEntries('2026-12', overrides)
  assert.equal(calendar.find((entry) => entry.id === added.id).amount, 150000)
  assert.equal(financeDemoTotals(financeDemoWeekEntries(today, overrides, accountIds)).OUT, before.OUT + 150000)
  assert.equal(added.source, 'MANUAL')
  assert.deepEqual(financeDemoMonthEntries('2026-12'), original)
  assert.deepEqual(financeDemoWeekEntries(today, overrides, []), [])
})

test('기존 일정의 월 경계 이동은 원 날짜에서 빠지고 새 날짜에 한 번만 표시된다', () => {
  const row = financeDemoMonthEntries('2026-12').find((entry) => entry.id === '2026-12-expense-28')
  const moved = financeDemoSaveEntry({ ...row, date: '2027-01-01' }, today, row.id)
  const overrides = { [moved.id]: moved }
  assert.ok(!financeDemoMonthEntries('2026-12', overrides).some((entry) => entry.id === row.id))
  assert.equal(financeDemoMonthEntries('2027-01', overrides).filter((entry) => entry.id === row.id).length, 1)
  assert.equal(financeDemoWeekEntries('2026-12-31', overrides, accountIds).filter((entry) => entry.id === row.id).length, 1)
  assert.equal(financeDemoMonthEntries('2026-12').find((entry) => entry.id === row.id).date, row.date)
  assert.ok(!financeDemoWeekEntries('2026-12-31', overrides, ['sales']).some((entry) => entry.id === row.id))
})

test('입력은 실제 날짜·정수 원 단위·계좌를 검증하고 잘못된 금액을 0원으로 만들지 않는다', () => {
  for (const amount of ['', '0', '-1', '1.5', 'Infinity', '1000000000']) assert.throws(() => financeDemoSaveEntry({ ...input, amount }, today, 'manual-1'), /금액/)
  for (const date of ['2026-12-06', '2027-02-30', '2027-12-08', '']) assert.throws(() => financeDemoSaveEntry({ ...input, date }, today, 'manual-1'), /예정일/)
  assert.throws(() => financeDemoSaveEntry({ ...input, accountId: 'unknown' }, today, 'manual-1'), /계좌/)
  assert.throws(() => financeDemoSaveEntry({ ...input, name: ' ' }, today, 'manual-1'), /이름/)
  assert.equal(financeDemoSaveEntry({ ...input, amount: '1' }, today, 'manual-1').amount, 1)
  assert.equal(financeDemoAddDays('2026-12-31', 1), '2027-01-01')
})


test('맞춤 자금 안내는 선택 계좌·30일 경계·변경 지출만 계산하고 제외 계좌는 합산하지 않는다', () => {
  const outlook = financeDemoOutlook('2026-12-07', 0, {}, ['operating'])
  assert.equal(outlook.firstShortage, '2026-12-10')
  assert.equal(outlook.lowest, -5124500)
  assert.equal(outlook.next.name, '사업자 카드 대금')
  assert.equal(outlook.benefitAmount, 744500)
  const salesOnly = financeDemoOutlook('2026-12-07', 2100000, {}, ['sales'])
  assert.equal(salesOnly.firstShortage, null)
  assert.equal(salesOnly.next, undefined)
  assert.equal(salesOnly.benefitAmount, 0)
  const updated = financeDemoOutlook('2026-12-07', 0, { '2026-12-expense-10': { id: '2026-12-expense-10', name: '사업자 카드 대금', date: '2026-12-11', direction: 'OUT', amount: 800000, accountId: 'operating' } }, ['operating'])
  assert.equal(updated.firstShortage, '2026-12-11')
  assert.equal(updated.lowest, -5144500)
})
