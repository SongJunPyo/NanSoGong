import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient, QueryObserver } from '@tanstack/react-query'
import { createApiTransport } from './auth-transport.js'
import { createCouponApi } from './coupon-server.js'
import { couponReadScopeKey, promotionsQueryOptions, promotionPerformanceQueryOptions, promotionRedemptionsQueryOptions } from '../features/coupon/coupon-read-queries.js'
import { couponPageAfterShrink } from '../features/coupon/couponReadModel.js'

const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }
const range = { from: '2026-11-01', to: '2026-11-30' }
const params = { ...range, status: 'RUNNING', page: 0 }
const page = (content) => ({ content, number: 0, last: true, totalPages: 1, totalElements: content.length })

test('혜택 HTTP 흐름: 인증 목록 → 같은 쿠폰 성과 → 취소·환불 내역 다음 페이지 → 재조회, null·0·서버 기간 보존', async () => {
  const calls = []
  const item = { coupon: { couponId: 44, issueQty: 100, usageLimitQty: 100 }, usage: { useCount: 0, discountAmount: 0, appliedSales: 0, usageRate: null, issuedCount: null } }
  const comparison = { comparable: false, before: { from: '2026-10-01', to: '2026-10-31' }, during: null, salesChange: null, limitations: ['NO_OPERATING_DAYS_IN_RANGE'] }
  const list = { storeId: 11, ...range, coupons: page([item]) }
  const performance = { ...range, item, comparison }
  const events = { source: 'STORED_POS_EVENTS', complete: false, events: page([{ redemptionId: 9, eventType: 'REFUND', discountAmount: -400, orderAmount: null }]) }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }), fetcher: async (url, options) => {
    calls.push({ url, options })
    return { ok: true, status: 200, json: async () => url.includes('/performance?') ? performance : url.includes('/redemptions?') ? events : list }
  } })
  const api = createCouponApi(transport.request)
  const cache = new QueryClient()
  try {
    assert.deepEqual(await cache.fetchQuery(promotionsQueryOptions(api, scope, params)), list)
    assert.deepEqual(await cache.fetchQuery(promotionPerformanceQueryOptions(api, scope, 44, range)), performance)
    assert.deepEqual(await cache.fetchQuery(promotionRedemptionsQueryOptions(api, scope, 44, range, 1)), events)
    await cache.invalidateQueries({ queryKey: couponReadScopeKey(scope) })
    await cache.fetchQuery(promotionsQueryOptions(api, scope, params))
    assert.equal(calls[0].url, '/api/stores/11/coupons?from=2026-11-01&to=2026-11-30&page=0&size=10&status=RUNNING')
    assert.equal(calls[1].url, '/api/stores/11/coupons/44/performance?from=2026-11-01&to=2026-11-30')
    assert.equal(calls[2].url, '/api/stores/11/coupons/44/redemptions?from=2026-11-01&to=2026-11-30&page=1&size=10')
    assert.equal(calls.length, 4)
    for (const { options } of calls) {
      assert.equal(options.headers.Authorization, 'Bearer test-access')
      assert.ok(options.signal instanceof AbortSignal)
      assert.equal(options.body, undefined)
      assert.equal(options.method, undefined)
    }
  } finally { cache.clear() }
})

test('조회 API는 잘못된 기간·상태·페이지를 전송하지 않고 종료 성공을 흉내내는 API가 없다', () => {
  let count = 0
  const api = createCouponApi(() => { count++ })
  for (const bad of [{ from: '', to: range.to }, { from: range.to, to: range.from }, { from: '2026-02-30', to: range.to }, { from: '2025-01-01', to: '2026-11-30' }]) {
    assert.throws(() => api.getPromotions(11, bad))
  }
  assert.throws(() => api.getPromotions(null, params))
  assert.throws(() => api.getPromotions(11, { ...params, status: 'STOPPED' }))
  assert.throws(() => api.getPromotions(11, { ...params, page: -1 }))
  assert.throws(() => api.getPromotionRedemptions(11, 44, range, { size: 101 }))
  assert.throws(() => api.getPromotionPerformance(11, null, range))
  assert.equal(api.endPromotion, undefined)
  assert.equal(count, 0)
})

test('혜택·사용 내역 마지막 페이지가 줄어들면 같은 조회 조건으로 유효한 페이지를 다시 읽는다', async () => {
  for (const kind of ['list', 'redemptions']) {
    const calls = []
    let total = 25
    const api = createCouponApi(async (url) => {
      const requested = Number(new URL(url, 'http://test.local').searchParams.get('page'))
      calls.push(requested)
      const totalPages = Math.ceil(total / 10)
      const content = requested < totalPages ? [{ id: requested * 10 + 1 }] : []
      const data = { content, number: requested, totalPages, totalElements: total, last: requested >= totalPages - 1 }
      return kind === 'list' ? { coupons: data } : { source: 'STORED_POS_EVENTS', complete: false, events: data }
    })
    const cache = new QueryClient()
    const options = (page) => kind === 'list' ? promotionsQueryOptions(api, scope, { ...params, page }) : promotionRedemptionsQueryOptions(api, scope, 44, range, page)
    const readPage = (result) => kind === 'list' ? result.coupons : result.events
    try {
      assert.equal(readPage(await cache.fetchQuery(options(2))).content[0].id, 21)
      total = 15
      await cache.invalidateQueries({ queryKey: couponReadScopeKey(scope) })
      const reduced = readPage(await cache.fetchQuery(options(2)))
      const nextPage = couponPageAfterShrink(2, reduced.totalPages)
      assert.equal(nextPage, 1)
      assert.equal(readPage(await cache.fetchQuery(options(nextPage))).content[0].id, 11)
      total = 0
      await cache.invalidateQueries({ queryKey: couponReadScopeKey(scope) })
      const empty = readPage(await cache.fetchQuery(options(nextPage)))
      const first = couponPageAfterShrink(nextPage, empty.totalPages)
      assert.equal(first, 0)
      assert.deepEqual(readPage(await cache.fetchQuery(options(first))).content, [])
      assert.deepEqual(calls, [2, 2, 1, 1, 0])
    } finally { cache.clear() }
  }
})

test('403·404·503은 원래 오류와 메시지를 보존하고, 성과 실패가 받은 목록을 지우지 않는다', async () => {
  for (const status of [403, 404, 503]) {
    const transport = createApiTransport({ getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }), fetcher: async () => ({ ok: false, status, json: async () => ({ code: 'COUPON_TEST_ERROR', message: '검증용 조회 오류' }) }) })
    await assert.rejects(createCouponApi(transport.request).getPromotionPerformance(11, 44, range), { message: '검증용 조회 오류', status })
  }
  const cache = new QueryClient()
  const api = { getPromotions: async () => ({ coupons: page([{ coupon: { couponId: 44 } }]) }), getPromotionPerformance: async () => { throw new Error('성과만 실패') } }
  try {
    const listKey = promotionsQueryOptions(api, scope, params)
    const list = await cache.fetchQuery(listKey)
    await assert.rejects(cache.fetchQuery(promotionPerformanceQueryOptions(api, scope, 44, range)), /성과만 실패/)
    assert.deepEqual(cache.getQueryData(listKey.queryKey), list)
  } finally { cache.clear() }
})

test('회원·세션·매장·기간·상태·페이지·쿠폰별로 캐시를 나누고, 늦은 이전 응답이 다음 쿠폰을 덮지 않는다', async () => {
  const api = {}
  const list = promotionsQueryOptions(api, scope, params)
  const detail = promotionPerformanceQueryOptions(api, scope, 44, range)
  const records = promotionRedemptionsQueryOptions(api, scope, 44, range)
  for (const change of [{ memberId: 8 }, { sessionEpoch: 3 }, { storeId: 12 }]) {
    assert.notDeepEqual(promotionsQueryOptions(api, { ...scope, ...change }, params).queryKey, list.queryKey)
    assert.notDeepEqual(promotionPerformanceQueryOptions(api, { ...scope, ...change }, 44, range).queryKey, detail.queryKey)
    assert.notDeepEqual(promotionRedemptionsQueryOptions(api, { ...scope, ...change }, 44, range).queryKey, records.queryKey)
  }
  for (const change of [{ from: '2026-11-02' }, { to: '2026-11-29' }, { status: 'ENDED' }, { page: 1 }, { size: 20 }]) assert.notDeepEqual(promotionsQueryOptions(api, scope, { ...params, ...change }).queryKey, list.queryKey)
  assert.notDeepEqual(promotionPerformanceQueryOptions(api, scope, 45, range).queryKey, detail.queryKey)
  assert.notDeepEqual(promotionRedemptionsQueryOptions(api, scope, 44, range, 1).queryKey, records.queryKey)
  for (const options of [list, detail, records]) { assert.equal(options.initialData, undefined); assert.equal(options.placeholderData, undefined) }
  assert.equal(promotionsQueryOptions(api, { ...scope, memberId: null }, params).enabled, false)
  assert.equal(promotionsQueryOptions(api, { ...scope, storeId: null }, params).enabled, false)
  assert.equal(promotionPerformanceQueryOptions(api, scope, null, range).enabled, false)
  let resolvePrevious
  const slowApi = { getPromotionPerformance: async (storeId, couponId) => couponId === 44 ? new Promise((r) => { resolvePrevious = r }) : { storeId, couponId } }
  const cache = new QueryClient()
  try {
    const old = promotionPerformanceQueryOptions(slowApi, scope, 44, range)
    const next = promotionPerformanceQueryOptions(slowApi, { ...scope, storeId: 12 }, 45, range)
    const pending = cache.fetchQuery(old)
    await cache.fetchQuery(next)
    resolvePrevious({ storeId: 11, couponId: 44 }); await pending
    assert.deepEqual(cache.getQueryData(next.queryKey), { storeId: 12, couponId: 45 })
  } finally { cache.clear() }
})

test('화면 이동 시 요청을 취소하고 새로고침은 현재 매장·세션의 목록/성과/내역만 무효화한다', async () => {
  const cache = new QueryClient()
  let signal
  const api = { getPromotionPerformance: (_store, _id, _range, options) => { signal = options.signal; return new Promise(() => {}) } }
  const observer = new QueryObserver(cache, promotionPerformanceQueryOptions(api, scope, 44, range))
  const unsubscribe = observer.subscribe(() => {})
  try {
    assert.equal(signal.aborted, false)
    unsubscribe()
    assert.equal(signal.aborted, true)
    const keys = [promotionsQueryOptions({}, scope, params).queryKey, promotionPerformanceQueryOptions({}, scope, 44, range).queryKey, promotionRedemptionsQueryOptions({}, scope, 44, range).queryKey]
    const foreign = promotionsQueryOptions({}, { ...scope, storeId: 12 }, params).queryKey
    for (const key of [...keys, foreign]) cache.setQueryData(key, { valid: true })
    await cache.invalidateQueries({ queryKey: couponReadScopeKey(scope) })
    for (const key of keys) assert.equal(cache.getQueryState(key).isInvalidated, true)
    assert.equal(cache.getQueryState(foreign).isInvalidated, false)
  } finally { unsubscribe(); cache.clear() }
})

test('실제 쿠폰 관리 조회·새 버전 저장·취소는 대상 ID와 중복 요청 키를 그대로 전달한다', async () => {
  const calls = []
  const api = createCouponApi(async (path, options) => { calls.push({ path, options }); return {} })
  const body = { condition: { name: '변경 쿠폰' }, expectedRevision: 2, reason: '할인 변경' }
  await api.getManagement(11, 44)
  await api.reviseCoupon(11, 44, body, 'request-44')
  await api.cancelCoupon(11, 44)
  assert.equal(calls[0].path, '/stores/11/coupons/44/management')
  assert.equal(calls[1].path, '/stores/11/coupons/44/revisions')
  assert.equal(calls[1].options.headers['Idempotency-Key'], 'request-44')
  assert.deepEqual(JSON.parse(calls[1].options.body), body)
  assert.equal(calls[2].path, '/stores/11/coupons/44/cancellations')
  assert.equal(calls[2].options.method, 'POST')
})
