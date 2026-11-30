import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient } from '@tanstack/react-query'
import { createSalesApi } from './sales-server.js'
import { createApiTransport } from './auth-transport.js'
import { cashflowQueryOptions, cashflowTransactionsQueryOptions } from '../features/sales/cashflow-queries.js'

const range = { from: '2026-11-01', to: '2026-11-30' }
const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }

test('입출금 HTTP 흐름: 인증 요청 → 기간 조회 → 선택일의 다음 거래 페이지, 부호·정밀도·null 보존', async () => {
  const calls = []
  const summary = { ...range, inAmount: 5000, outAmount: 2000, netAmount: 3000,
    days: [{ date: '2026-11-01', inAmount: 5000, outAmount: 2000, netAmount: 3000 }, { date: '2026-11-30', inAmount: null, outAmount: null, netAmount: null }] }
  const transactions = { content: [{ id: 99, direction: 'OUT', amount: 2000, timePrecision: 'DATE', category: 'NEEDS_CHECK', account: { accountMask: '100-***-0001' } }], totalPages: 2, number: 1 }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      return { ok: true, status: 200, json: async () => url.includes('/transactions?') ? transactions : summary }
    } })
  const api = createSalesApi(transport.request)
  const cache = new QueryClient()
  try {
    assert.deepEqual(await cache.fetchQuery(cashflowQueryOptions(api, scope, range)), summary)
    assert.deepEqual(await cache.fetchQuery(cashflowTransactionsQueryOptions(api, scope, '2026-11-01', 1)), transactions)
    assert.equal(calls[0].url, '/api/stores/11/sales/cashflow?from=2026-11-01&to=2026-11-30')
    assert.equal(calls[1].url, '/api/stores/11/sales/cashflow/transactions?from=2026-11-01&to=2026-11-01&page=1&size=10')
    for (const { options } of calls) {
      assert.equal(options.headers.Authorization, 'Bearer test-access')
      assert.equal(options.signal instanceof AbortSignal, true)
      assert.equal(options.body, undefined)
    }
  } finally { cache.clear() }
})

test('조회 실패와 다른 매장 403은 원래 서버 메시지를 유지하고 예시·0원으로 대체하지 않는다', async () => {
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async () => ({ ok: false, status: 403, json: async () => ({ message: '내 매장이 아니에요.', code: 'STORE_FORBIDDEN' }) }) })
  await assert.rejects(createSalesApi(transport.request).getCashflow(99, range), { message: '내 매장이 아니에요.', status: 403 })
})

test('매장·회원·세션·기간·날짜·페이지별로 캐시를 나누고 늦은 이전 응답이 새 매장을 덮어쓰지 않는다', async () => {
  let resolvePrevious
  const cache = new QueryClient()
  const api = { getCashflow: (storeId) => storeId === 11 ? new Promise((resolve) => { resolvePrevious = resolve }) : Promise.resolve({ storeId }) }
  const previous = cashflowQueryOptions(api, scope, range)
  const next = cashflowQueryOptions(api, { ...scope, storeId: 12 }, range)
  try {
    const pending = cache.fetchQuery(previous)
    assert.deepEqual(await cache.fetchQuery(next), { storeId: 12 })
    resolvePrevious({ storeId: 11 })
    await pending
    assert.deepEqual(cache.getQueryData(next.queryKey), { storeId: 12 })
    for (const changed of [{ memberId: 8 }, { sessionEpoch: 3 }, { storeId: 12 }]) {
      assert.notDeepEqual(cashflowQueryOptions(api, { ...scope, ...changed }, range).queryKey, previous.queryKey)
    }
    assert.notDeepEqual(cashflowQueryOptions(api, scope, { ...range, from: '2026-11-02' }).queryKey, previous.queryKey)
    const day = cashflowTransactionsQueryOptions(api, scope, '2026-11-01', 0)
    assert.notDeepEqual(day.queryKey, cashflowTransactionsQueryOptions(api, scope, '2026-11-02', 0).queryKey)
    assert.notDeepEqual(day.queryKey, cashflowTransactionsQueryOptions(api, scope, '2026-11-01', 1).queryKey)
    assert.equal(previous.placeholderData, undefined)
    assert.equal(cashflowQueryOptions(api, { ...scope, storeId: null }, range).enabled, false)
    assert.equal(cashflowQueryOptions(api, { ...scope, memberId: null }, range).enabled, false)
    assert.equal(cashflowTransactionsQueryOptions(api, scope, '2026-11-01', 0, false).enabled, false)
  } finally { cache.clear() }
})

test('잘못된 기간은 서버에 보내지 않는다', () => {
  const api = createSalesApi(() => assert.fail('잘못된 입력으로 요청하면 안 됨'))
  assert.throws(() => api.getCashflow(11, { from: '2024-01-01', to: '2025-01-01' }), /366/)
  assert.throws(() => api.getCashflow(null, range), /매장/)
})
