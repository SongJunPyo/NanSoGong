import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient, QueryObserver } from '@tanstack/react-query'
import { createApiTransport } from './auth-transport.js'
import { createSalesApi } from './sales-server.js'
import { salesForecastQueryOptions } from '../features/sales/sales-queries.js'

const range = { from: '2026-11-01', to: '2026-11-30' }
const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }

test('예상 판매액 HTTP 흐름: 인증 조회 → 기간 변경 → 재조회, 실제/예측/null/메타데이터 보존', async () => {
  const calls = []
  const response = { ...range, today: '2026-11-15', status: 'PARTIAL', actual: [{ date: '2026-11-14', amount: null }],
    forecast: [{ date: '2026-11-15', amount: 0 }, { date: '2026-11-16', amount: null, receivedAmount: 1234 }],
    totals: { total: null }, modelVersions: ['placeholder-ma'], limitations: ['EARLIER_DATA_INCLUDED'] }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }), fetcher: async (url, options) => {
    calls.push({ url, options }); return { ok: true, status: 200, json: async () => response }
  } })
  const cache = new QueryClient()
  const api = createSalesApi(transport.request)
  try {
    const options = salesForecastQueryOptions(api, scope, range)
    assert.deepEqual(await cache.fetchQuery(options), response)
    await cache.fetchQuery(salesForecastQueryOptions(api, scope, { ...range, to: '2026-11-29' }))
    await cache.invalidateQueries({ queryKey: ['sales', 'forecast', 7, 2, 11] })
    await cache.fetchQuery(options)
    assert.equal(calls[0].url, '/api/stores/11/sales/forecast?from=2026-11-01&to=2026-11-30')
    assert.match(calls[1].url, /to=2026-11-29/)
    assert.equal(calls.length, 3)
    for (const { options } of calls) { assert.equal(options.headers.Authorization, 'Bearer test-access'); assert.ok(options.signal instanceof AbortSignal); assert.equal(options.body, undefined) }
  } finally { cache.clear() }
})

test('예측 조회 오류를 목업이나 0원으로 대체하지 않고 잘못된 기간은 전송하지 않는다', async () => {
  const api = createSalesApi(async () => { throw Object.assign(new Error('예측을 읽지 못했어요'), { status: 503 }) })
  await assert.rejects(api.getSalesForecast(11, range), { message: '예측을 읽지 못했어요', status: 503 })
  assert.throws(() => api.getSalesForecast(null, range), /매장/)
  assert.throws(() => api.getSalesForecast(11, { from: range.to, to: range.from }), /시작일/)
  assert.throws(() => api.getSalesForecast(11, { from: '2025-01-01', to: range.to }), /366/)
})

test('회원·세션·매장·기간별 예측 캐시와 늦은 응답을 분리한다', async () => {
  let resolveOld
  const api = { getSalesForecast: (storeId) => storeId === 11 ? new Promise((r) => { resolveOld = r }) : Promise.resolve({ storeId }) }
  const cache = new QueryClient()
  const old = salesForecastQueryOptions(api, scope, range)
  const next = salesForecastQueryOptions(api, { ...scope, storeId: 12 }, range)
  try {
    const pending = cache.fetchQuery(old)
    await cache.fetchQuery(next); resolveOld({ storeId: 11 }); await pending
    assert.deepEqual(cache.getQueryData(next.queryKey), { storeId: 12 })
    for (const change of [{ memberId: 8 }, { sessionEpoch: 3 }, { storeId: 12 }]) assert.notDeepEqual(salesForecastQueryOptions(api, { ...scope, ...change }, range).queryKey, old.queryKey)
    for (const change of [{ from: '2026-11-02' }, { to: '2026-11-29' }]) assert.notDeepEqual(salesForecastQueryOptions(api, scope, { ...range, ...change }).queryKey, old.queryKey)
    assert.equal(old.initialData, undefined); assert.equal(old.placeholderData, undefined)
    assert.equal(salesForecastQueryOptions(api, { ...scope, memberId: null }, range).enabled, false)
    assert.equal(salesForecastQueryOptions(api, { ...scope, storeId: null }, range).enabled, false)
  } finally { cache.clear() }
})

test('화면 이탈 시 예측 요청을 취소한다', () => {
  let signal
  const api = { getSalesForecast: (_store, _range, options) => { signal = options.signal; return new Promise(() => {}) } }
  const cache = new QueryClient()
  const observer = new QueryObserver(cache, salesForecastQueryOptions(api, scope, range))
  const unsubscribe = observer.subscribe(() => {})
  assert.equal(signal.aborted, false); unsubscribe(); assert.equal(signal.aborted, true); cache.clear()
})
