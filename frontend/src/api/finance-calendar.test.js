import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient } from '@tanstack/react-query'
import { createSalesApi } from './sales-server.js'
import { cashflowQueryOptions, cashflowTransactionsQueryOptions } from '../features/sales/cashflow-queries.js'
import { cashflowDayKnown, cashflowMonthCells, shiftCashflowMonth } from '../utils/cashflow.js'
import { financeCalendarAmount, financeCalendarRange } from '../features/finance/financeModel.js'

const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }

test('금융 캘린더 월 조회 → 날짜 상세 → 다음 거래 페이지: 기존 서버 입출금 계약과 null·0 보존', async () => {
  const calls = []
  const response = { ...financeCalendarRange('2026-11'), inAmount: 10000, outAmount: 12000, netAmount: -2000,
    receivedFrom: '2026-11-01', syncedUntil: '2026-11-02T09:00:00Z', connections: [{ status: 'CONNECTED' }],
    days: [{ date: '2026-11-01', inAmount: 10000, outAmount: 12000, netAmount: -2000 },
      { date: '2026-11-02', inAmount: 0, outAmount: 0, netAmount: 0 },
      { date: '2026-11-03', inAmount: null, outAmount: null, netAmount: null }] }
  const transactions = { content: [{ id: 99, direction: 'OUT', amount: 12000, timePrecision: 'DATE', date: '2026-11-01', category: 'NEEDS_CHECK', account: { accountMask: '100-***-0001' } }], totalPages: 2, number: 1 }
  const api = createSalesApi(async (path) => { calls.push(path); return path.includes('/transactions?') ? transactions : response })
  const cache = new QueryClient()
  try {
    const monthly = await cache.fetchQuery(cashflowQueryOptions(api, scope, financeCalendarRange('2026-11')))
    assert.deepEqual(monthly, response)
    assert.equal(cashflowDayKnown(monthly.days[1]), true)
    assert.equal(cashflowDayKnown(monthly.days[2]), false)
    const selected = monthly.days[0]
    assert.ok(cashflowMonthCells('2026-11').includes(selected.date))
    assert.equal(financeCalendarAmount(selected.inAmount, 'IN'), '+10,000')
    assert.equal(financeCalendarAmount(selected.outAmount, 'OUT'), '−12,000')
    const detail = await cache.fetchQuery(cashflowTransactionsQueryOptions(api, scope, selected.date, 1))
    assert.equal(detail.content[0].amount, 12000)
    assert.equal(detail.content[0].timePrecision, 'DATE')
    assert.equal(detail.content[0].account.accountMask, '100-***-0001')
    const monthParams = new URL(calls[0], 'https://test.invalid').searchParams
    assert.deepEqual([monthParams.get('from'), monthParams.get('to')], ['2026-11-01', '2026-11-30'])
    const params = new URL(calls[1], 'https://test.invalid').searchParams
    assert.deepEqual([params.get('from'), params.get('to'), params.get('page')], ['2026-11-01', '2026-11-01', '1'])
  } finally { cache.clear() }
})

test('월·회원·세션·매장 키 분리와 실패 전달: 합성 거래나 0원으로 채우지 않는다', async () => {
  const month = financeCalendarRange('2026-12')
  const api = createSalesApi(async () => { throw new Error('조회할 수 없어요') })
  const current = cashflowQueryOptions(api, scope, month)
  for (const other of [{ ...scope, memberId: 8 }, { ...scope, sessionEpoch: 3 }, { ...scope, storeId: 12 }]) {
    assert.notDeepEqual(current.queryKey, cashflowQueryOptions(api, other, month).queryKey)
  }
  assert.notDeepEqual(current.queryKey, cashflowQueryOptions(api, scope, financeCalendarRange('2026-11')).queryKey)
  await assert.rejects(current.queryFn({}), /조회할 수 없어요/)
})

test('월 전체 범위는 연도·윤년·미래 월에도 끝날까지 조회하고 잘못된 월은 차단한다', () => {
  assert.deepEqual(financeCalendarRange('2028-02'), { from: '2028-02-01', to: '2028-02-29' })
  assert.equal(financeCalendarRange('2027-02').to, '2027-02-28')
  assert.equal(financeCalendarRange(shiftCashflowMonth('2026-12', 1)).to, '2027-01-31')
  for (const month of ['2026-13', '2026-2', '1899-12', '2101-01', null]) assert.throws(() => financeCalendarRange(month), RangeError)
  assert.equal(financeCalendarAmount(1800000, 'OUT'), '−180만')
})
