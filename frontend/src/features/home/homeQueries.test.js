import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient, QueryObserver } from '@tanstack/react-query'
import { homeQueryOptions } from './homeQueries.js'
import { createHomeApi } from '../../api/home-server.js'

const scope = { memberId: 1, sessionEpoch: 2, storeId: 7 }
const settle = () => new Promise((resolve) => setTimeout(resolve, 0))

test('캐시는 회원·세션·매장·월·재고/입고 페이지를 모두 구분하고 미선택 조회는 꺼둔다', () => {
  const api = createHomeApi(() => {})
  const options = (s, params) => homeQueryOptions(api, s, 'briefing', params)
  const initial = options(scope, { inventoryPage: 0, receivingPage: 0 })
  for (const changed of [options({ ...scope, storeId: 8 }, {}), options({ ...scope, memberId: 2 }, {}), options({ ...scope, sessionEpoch: 3 }, {}), options(scope, { inventoryPage: 1 }), options(scope, { receivingPage: 1 })]) assert.notDeepEqual(initial.queryKey, changed.queryKey)
  assert.notDeepEqual(homeQueryOptions(api, scope, 'calendar', { month: 11 }).queryKey, homeQueryOptions(api, scope, 'calendar', { month: 12 }).queryKey)
  assert.equal(options({ ...scope, storeId: null }, {}).enabled, false)
  assert.equal(options({ ...scope, memberId: null }, {}).enabled, false)
  assert.equal(initial.initialData, undefined)
  assert.equal(initial.placeholderData, undefined)
})

test('조회→매장 전환→늦은 이전 응답→서버 오류→재시도 흐름에서 다른 매장 자료를 보여 주지 않는다', async () => {
  const pending = new Map()
  const api = createHomeApi((path, { signal }) => new Promise((resolve, reject) => pending.set(path, { resolve, reject, signal })))
  const client = new QueryClient({ defaultOptions: { queries: { gcTime: Infinity } } })
  const observer = new QueryObserver(client, homeQueryOptions(api, scope, 'overview'))
  const seen = []
  const unsubscribe = observer.subscribe((state) => seen.push({ status: state.status, data: state.data }))
  try {
    pending.get('/stores/7/home').resolve({ storeId: 7, sales: 100 })
    await settle()
    assert.equal(observer.getCurrentResult().data.storeId, 7)
    observer.setOptions(homeQueryOptions(api, { ...scope, storeId: 8 }, 'overview'))
    assert.equal(observer.getCurrentResult().data, undefined)
    pending.get('/stores/8/home').resolve({ storeId: 8, sales: 200 })
    await settle()
    assert.equal(observer.getCurrentResult().data.storeId, 8)
    observer.setOptions(homeQueryOptions(api, { ...scope, storeId: 9 }, 'overview'))
    const previous = pending.get('/stores/9/home')
    observer.setOptions(homeQueryOptions(api, { ...scope, storeId: 10 }, 'overview'))
    assert.equal(previous.signal.aborted, true)
    previous.resolve({ storeId: 9, sales: 999 })
    pending.get('/stores/10/home').reject(new Error('서버 점검 중이에요.'))
    await settle()
    assert.equal(observer.getCurrentResult().data, undefined)
    assert.equal(observer.getCurrentResult().error.message, '서버 점검 중이에요.')
    const retry = observer.refetch()
    pending.get('/stores/10/home').resolve({ storeId: 10, sales: 0 })
    await retry
    assert.equal(observer.getCurrentResult().data.sales, 0)
    assert.ok(!seen.some((value) => value.data?.storeId === 9))
  } finally { unsubscribe(); client.clear() }
})

test('캘린더는 마운트/월/반경/포커스 변경으로 호출하지 않고 새로고침에서만 조회한다', async () => {
  const { homeCalendarQueryOptions } = await import('./homeQueries.js')
  const calls = []
  const api = { getHomeCalendarMonth: async (storeId, params) => { calls.push({ storeId, params });return { entries: { content: [] } } } }
  const client = new QueryClient({ defaultOptions: { queries: { gcTime: Infinity } } })
  const options = (month, radiusMeters) => homeCalendarQueryOptions(api, scope, { year: 2026, month, radiusMeters })
  const observer = new QueryObserver(client, options(12, 1000))
  const unsubscribe = observer.subscribe(() => {})
  try {
    await settle();assert.equal(calls.length, 0)
    observer.setOptions(options(8, 500));await settle();assert.equal(calls.length, 0)
    await client.invalidateQueries({ queryKey: ['home', 'calendar'] });assert.equal(calls.length, 0)
    await observer.refetch();assert.equal(calls.length, 1)
    assert.equal(calls[0].params.month, 8);assert.equal(calls[0].params.radiusMeters, 500)
    assert.equal(options(8, 500).refetchOnWindowFocus, false)
    assert.equal(options(8, 500).refetchOnReconnect, false)
  } finally { unsubscribe();client.clear() }
})
