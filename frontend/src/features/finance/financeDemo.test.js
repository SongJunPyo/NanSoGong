import test from 'node:test'
import assert from 'node:assert/strict'
import { FINANCE_DEMO_ACCOUNTS, financeDemoAddDays, financeDemoOutlook, financeDemoSaveEntry, financeDemoTotals, financeMergeEntries, financePlanEntries, financeWeekEntries } from './financeDemo.js'

const today = '2026-12-07' // 월요일
const accountIds = FINANCE_DEMO_ACCOUNTS.map((account) => account.id)
const input = { name: '추가 원두 대금', date: '2026-12-08', amount: '150,000', direction: 'OUT', accountId: 'operating' }
const plan = {
  undatedExpenses: 2,
  settlements: { overdueCount: 1, overdueAmount: 99000, entries: [
    { date: '2026-12-05', channel: '신한', amount: 99000, count: 1 }, // 지난 미입금: 예정에 넣지 않는다
    { date: '2026-12-08', channel: '신한', amount: 120000, count: 3 },
    { date: '2026-12-09', channel: '간편결제 정산', amount: 50000.5, count: 1 }, // 원 단위로 반올림
    { date: '2026-12-09', channel: '현대', amount: 0, count: 1 }, // 0원은 넣지 않는다
  ] },
  expenses: [
    { expenseId: 1, category: 'RENT', amount: 1200000, paymentDate: '2026-12-10', label: null, needsPaymentDate: false, suggestedDate: null },
    { expenseId: 2, category: 'UTILITY', amount: 186000, paymentDate: null, label: '12월분 전기 요금 고지서 확인 후 납부 예정, 관리사무소 문의 필요', needsPaymentDate: true, suggestedDate: '2026-12-20' },
    { expenseId: 3, category: 'FEE', amount: 33000, paymentDate: null, label: 'POS 월 이용료', needsPaymentDate: true, suggestedDate: null },
  ],
}

test('자금 계획 → 화면 일정: 지난 정산은 빼고 따로 알리며, 제안일(suggestedDate)을 결제일로 쓰지 않는다', () => {
  const { entries, undated, overdue } = financePlanEntries(plan, today)
  assert.deepEqual(entries.map((entry) => [entry.date, entry.name, entry.direction, entry.amount, entry.accountId]), [
    ['2026-12-08', '신한 정산', 'IN', 120000, 'sales'],
    ['2026-12-09', '간편결제 정산', 'IN', 50001, 'sales'],
    ['2026-12-10', '월세', 'OUT', 1200000, 'operating'],
  ])
  assert.equal(undated, 2) // 서버 undatedExpenses 그대로
  assert.deepEqual(overdue, { count: 1, amount: 99000 })
  // 서버 일정을 그대로 수정해도 폼 검증(이름 40자 · 정수 원)을 통과한다
  for (const entry of entries) assert.doesNotThrow(() => financeDemoSaveEntry({ ...entry }, today, entry.id))
  assert.deepEqual(financePlanEntries({ undatedExpenses: 0, settlements: { overdueCount: 0, overdueAmount: 0, entries: [] }, expenses: [] }, today), { entries: [], undated: 0, overdue: { count: 0, amount: 0 } })
})

test('직접 추가 · 수정은 서버 일정을 덮고 선택 계좌만 남기며 원본을 바꾸지 않는다', () => {
  const { entries } = financePlanEntries(plan, today)
  const snapshot = structuredClone(entries)
  const added = financeDemoSaveEntry(input, today, 'manual-1')
  const moved = { ...entries[2], date: '2026-12-11', source: 'MANUAL' }
  const merged = financeMergeEntries(entries, { [added.id]: added, [moved.id]: moved }, accountIds)
  assert.equal(merged.filter((entry) => entry.id === moved.id).length, 1)
  assert.equal(merged.find((entry) => entry.id === moved.id).date, '2026-12-11')
  assert.ok(merged.some((entry) => entry.id === 'manual-1'))
  assert.deepEqual(entries, snapshot)
  assert.ok(financeMergeEntries(entries, {}, ['sales']).every((entry) => entry.direction === 'IN'))
  assert.deepEqual(financeMergeEntries(entries, {}, []), [])
})

test('이번 주는 오늘부터 일요일까지, 일요일이면 그날 하루', () => {
  const rows = ['2026-12-06', '2026-12-07', '2026-12-13', '2026-12-14'].map((date) => ({ id: date, date, direction: 'IN', amount: 1 }))
  assert.deepEqual(financeWeekEntries(rows, today).map((entry) => entry.date), ['2026-12-07', '2026-12-13'])
  assert.deepEqual(financeWeekEntries(rows, '2026-12-13').map((entry) => entry.date), ['2026-12-13'])
  assert.deepEqual(financeDemoTotals(financeWeekEntries(rows, today)), { IN: 2, OUT: 0 })
})

test('입력은 실제 날짜·정수 원 단위·계좌를 검증하고 잘못된 금액을 0원으로 만들지 않는다', () => {
  for (const amount of ['', '0', '-1', '1.5', 'Infinity', '1000000000']) assert.throws(() => financeDemoSaveEntry({ ...input, amount }, today, 'manual-1'), /금액/)
  for (const date of ['2026-12-06', '2027-02-30', '2027-01-06', '']) assert.throws(() => financeDemoSaveEntry({ ...input, date }, today, 'manual-1'), /예정일/)
  assert.throws(() => financeDemoSaveEntry({ ...input, accountId: 'unknown' }, today, 'manual-1'), /계좌/)
  assert.throws(() => financeDemoSaveEntry({ ...input, name: ' ' }, today, 'manual-1'), /이름/)
  assert.equal(financeDemoSaveEntry({ ...input, amount: '1' }, today, 'manual-1').amount, 1)
  assert.equal(financeDemoSaveEntry({ ...input, date: '2027-01-05' }, today, 'manual-1').date, '2027-01-05') // 30일째
  assert.equal(financeDemoAddDays('2026-12-31', 1), '2027-01-01')
})

test('예시 잔액 + 정산 − 비용으로 최저 잔액 · 첫 부족일을 내고 30일 밖 일정은 빼지 않는다', () => {
  const { entries } = financePlanEntries(plan, today)
  const utility = { id: 'manual-2', date: '2026-12-20', name: '전기 요금', amount: 186000, direction: 'OUT', accountId: 'operating' }
  const late = { id: 'manual-9', date: financeDemoAddDays(today, 30), name: '먼 지출', amount: 9999999, direction: 'OUT', accountId: 'operating' }
  const outlook = financeDemoOutlook(today, 1000000, [...entries, utility, late])
  // 100만 + 12만(8일) + 5만 1(9일) − 120만(10일) = −2만 9,999 → 10일부터 부족, 20일 직접 추가한 전기 요금 뒤 최저
  assert.equal(outlook.firstShortage, '2026-12-10')
  assert.equal(outlook.lowest, 1000000 + 120000 + 50001 - 1200000 - 186000)
  assert.equal(outlook.next.name, '월세')
  assert.equal(outlook.benefitAmount, 186000)
  const enough = financeDemoOutlook(today, 5000000, entries)
  assert.equal(enough.firstShortage, null)
  assert.equal(financeDemoOutlook(today, 0, []).next, undefined)
})
