import assert from 'node:assert/strict'
import test from 'node:test'
import { QueryClient } from '@tanstack/react-query'
import { createSalesApi } from '../../api/sales-server.js'
import { salesProfitQueryOptions, salesSummaryQueryOptions } from './sales-queries.js'
import { profitSummaryText } from './profitModel.js'

test('매출 카드 예상 이익은 서버 금액의 양수·실제 0·손실과 미확인 비용 상태를 보존한다', () => {
  const data = { status: 'CONFIRMED', expectedProfit: 30000 }
  assert.equal(profitSummaryText({ data }), '예상 이익은 30,000원입니다.')
  assert.equal(profitSummaryText({ data: { ...data, expectedProfit: 0 } }), '예상 이익은 0원입니다.')
  assert.equal(profitSummaryText({ data: { ...data, expectedProfit: -12850 } }), '예상 이익은 −12,850원입니다.')
  assert.equal(profitSummaryText({ data: { ...data, status: 'EXPENSES_UNCONFIRMED' } }), '예상 이익은 30,000원입니다. · 입력된 비용 기준')
})

test('미수신·자료 부족·조회 중·실패를 임의의 이익 금액으로 채우지 않는다', () => {
  assert.equal(profitSummaryText({ isPending: true }), '예상 이익을 조회 중이에요.')
  assert.equal(profitSummaryText({}), '예상 이익을 확인할 수 없어요.')
  assert.equal(profitSummaryText({ data: { status: 'UNAVAILABLE', expectedProfit: null } }), '예상 이익을 확인할 수 없어요.')
  assert.equal(profitSummaryText({ data: { status: 'CONFIRMED', expectedProfit: null } }), '예상 이익을 확인할 수 없어요.')
  assert.equal(profitSummaryText({ data: { status: 'CONFIRMED', expectedProfit: 30000 }, isError: true }), '예상 이익을 불러오지 못했어요.')
})

test('매출 조회 → 같은 기간 이익 조회 → 기간 변경: 서버 경로·기간과 캐시를 함께 전환한다', async () => {
  const calls = []
  const api = createSalesApi(async (path) => {
    calls.push(path)
    return path.includes('/profit?') ? { status: 'CONFIRMED', expectedProfit: path.includes('2026-11-27') ? 30000 : 7000 } : { totals: { salesAmount: 100000 } }
  })
  const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }
  const range = { from: '2026-11-27', to: '2026-12-03' }
  const cache = new QueryClient()
  try {
    await cache.fetchQuery(salesSummaryQueryOptions(api, scope, { ...range, groupBy: 'DAY' }))
    const first = await cache.fetchQuery(salesProfitQueryOptions(api, scope, range))
    assert.equal(profitSummaryText({ data: first }), '예상 이익은 30,000원입니다.')
    for (const path of calls) {
      const url = new URL(path, 'https://test.invalid')
      assert.ok(url.pathname.startsWith('/stores/11/sales/'))
      assert.equal(url.searchParams.get('from'), range.from)
      assert.equal(url.searchParams.get('to'), range.to)
    }
    const nextRange = { from: '2026-12-01', to: '2026-12-03' }
    const next = await cache.fetchQuery(salesProfitQueryOptions(api, scope, nextRange))
    assert.equal(next.expectedProfit, 7000)
    const original = salesProfitQueryOptions(api, scope, range)
    assert.equal(cache.getQueryData(original.queryKey).expectedProfit, 30000)
    for (const other of [{ ...scope, memberId: 8 }, { ...scope, sessionEpoch: 3 }, { ...scope, storeId: 12 }]) {
      assert.equal(cache.getQueryData(salesProfitQueryOptions(api, other, range).queryKey), undefined)
    }
  } finally { cache.clear() }
})

test('재조회 실패 뒤 남은 캐시를 현재 이익으로 표시하지 않고 재시도 성공 때 복구한다', async () => {
  let fail = false
  const api = createSalesApi(async () => {
    if (fail) throw new Error('원가 조회 실패')
    return { status: 'CONFIRMED', expectedProfit: 30000 }
  })
  const cache = new QueryClient()
  const options = salesProfitQueryOptions(api, { memberId: 7, sessionEpoch: 2, storeId: 11 }, { from: '2026-12-01', to: '2026-12-03' })
  try {
    await cache.fetchQuery(options)
    fail = true
    await assert.rejects(cache.fetchQuery(options), /원가 조회 실패/)
    const state = cache.getQueryState(options.queryKey)
    assert.equal(state.data.expectedProfit, 30000)
    assert.equal(profitSummaryText({ data: state.data, isError: state.status === 'error' }), '예상 이익을 불러오지 못했어요.')
    fail = false
    assert.equal(profitSummaryText({ data: await cache.fetchQuery(options) }), '예상 이익은 30,000원입니다.')
  } finally { cache.clear() }
})
