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

test('캘린더는 첫 진입·새 달을 자동 조회하고 같은 조건의 캐시를 화면 복귀 시 즉시 재사용한다', async () => {
  const { homeCalendarQueryOptions } = await import('./homeQueries.js')
  const calls = []
  const api = { getHomeCalendarMonth: async (storeId, params) => { calls.push({ storeId, params });return { storeId, month: params.month, entries: { content: [] } } } }
  const client = new QueryClient({ defaultOptions: { queries: { gcTime: Infinity } } })
  const options = (month, radiusMeters) => homeCalendarQueryOptions(api, scope, { year: 2026, month, radiusMeters })
  let observer = new QueryObserver(client, options(12, 1000))
  let unsubscribe = observer.subscribe(() => {})
  try {
    await settle();assert.equal(calls.length, 1)
    assert.equal(observer.getCurrentResult().data.month, 12)
    unsubscribe()
    observer = new QueryObserver(client, options(12, 1000))
    assert.equal(observer.getCurrentResult().data.month, 12)
    unsubscribe = observer.subscribe(() => {})
    await settle();assert.equal(calls.length, 1)
    observer.setOptions(options(8, 1000))
    assert.equal(observer.getCurrentResult().data, undefined)
    await settle();assert.equal(calls.length, 2)
    assert.equal(observer.getCurrentResult().data.month, 8)
    observer.setOptions(options(12, 1000))
    assert.equal(observer.getCurrentResult().data.month, 12)
    await settle();assert.equal(calls.length, 2)
    await observer.refetch();assert.equal(calls.length, 3)
    assert.ok(calls.every((call) => call.params.radiusMeters === 1000))
    assert.equal(options(12, 1000).staleTime, 5 * 60_000)
    assert.equal(options(8, 500).refetchOnWindowFocus, false)
    assert.equal(options(8, 500).refetchOnReconnect, false)
  } finally { unsubscribe();client.clear() }
})

test('오래된 달력 캐시는 자동 갱신 중·실패 후에도 유지하고 다른 매장에는 재사용하지 않는다', async () => {
  const { homeCalendarQueryOptions } = await import('./homeQueries.js')
  const failure = new Error('일정 서버 점검 중이에요.')
  let fail = true
  const api = { getHomeCalendarMonth: async (storeId) => { if (fail) throw failure;return { storeId, entries: { content: [] } } } }
  const params = { year: 2026, month: 12, radiusMeters: 1000 }
  const options = (s = scope) => homeCalendarQueryOptions(api, s, params)
  const client = new QueryClient({ defaultOptions: { queries: { gcTime: Infinity } } })
  const cached = { storeId: 7, entries: { content: [{ id: 'christmas' }] } }
  client.setQueryData(options().queryKey, cached, { updatedAt: Date.now() - 6 * 60_000 })
  const observer = new QueryObserver(client, options())
  const unsubscribe = observer.subscribe(() => {})
  try {
    assert.deepEqual(observer.getCurrentResult().data, cached)
    assert.equal(observer.getCurrentResult().isFetching, true)
    await settle()
    assert.equal(observer.getCurrentResult().error, failure)
    assert.deepEqual(observer.getCurrentResult().data, cached)
    fail = false
    await observer.refetch()
    assert.equal(observer.getCurrentResult().isSuccess, true)
    observer.setOptions(options({ ...scope, storeId: 8 }))
    assert.equal(observer.getCurrentResult().data, undefined)
    await settle();assert.equal(observer.getCurrentResult().data.storeId, 8)
    assert.equal(options({ ...scope, storeId: null }).enabled, false)
  } finally { unsubscribe();client.clear() }
})

test('홈 AI 분석 작업 · 제안 목록 · 브리핑 무효화 키는 회원 · 세션 · 매장별로 나뉘고 끝난 작업은 다시 묻지 않는다', async () => {
  const { homeAnalysisJobQueryOptions, homeSuggestionsQueryOptions, homeBriefingKey } = await import('./homeQueries.js')
  const a = { memberId: 1, sessionEpoch: 2, storeId: 3 }
  const b = { ...a, storeId: 4 }
  const job = homeAnalysisJobQueryOptions({}, a, 9, ['SUCCEEDED', 'FAILED'])
  assert.notDeepEqual(job.queryKey, homeAnalysisJobQueryOptions({}, b, 9, []).queryKey)
  assert.equal(job.refetchInterval({ state: { status: 'success', data: { status: 'RUNNING' } } }), 2000)
  assert.equal(job.refetchInterval({ state: { status: 'success', data: { status: 'FAILED' } } }), false)
  assert.equal(job.refetchInterval({ state: { status: 'error' } }), false)
  assert.equal(homeAnalysisJobQueryOptions({}, a, null, []).enabled, false)
  assert.notDeepEqual(homeSuggestionsQueryOptions({}, a, 0).queryKey, homeSuggestionsQueryOptions({}, b, 0).queryKey)
  assert.deepEqual(homeBriefingKey(a), ['home', 'briefing', 1, 2, 3])
})

test('시작 응답으로 브리핑의 AI 칸만 바꾸고 다른 칸 · 빈 응답 · 없는 브리핑은 그대로 둔다', async () => {
  const { withStartedAnalysis } = await import('./homeQueries.js')
  const briefing = { inventory: { available: true, data: { content: [1] } }, aiAnalysis: { available: false, data: null, error: { code: 'X', message: 'm' } } }
  const started = { businessDate: '2026-12-04', result: null, runningJob: { jobId: 9, status: 'PENDING' }, failedJob: null, stale: false, staleReason: null }
  const next = withStartedAnalysis(briefing, started)
  assert.deepEqual(next.aiAnalysis, { available: true, data: started, error: null })
  assert.equal(next.inventory, briefing.inventory)
  assert.equal(withStartedAnalysis(briefing, null), briefing)
  assert.equal(withStartedAnalysis(undefined, started), undefined)
  // 브리핑이 작업 9의 끝(결과 · 실패)을 이미 알면 시작 당시의 '진행 중'으로 덮지 않는다
  const ended = (data) => ({ ...briefing, aiAnalysis: { available: true, data: { ...started, runningJob: null, ...data }, error: null } })
  const doneBriefing = ended({ resultJobId: 9 })
  assert.equal(withStartedAnalysis(doneBriefing, started), doneBriefing)
  const failedBriefing = ended({ failedJob: { jobId: 10, status: 'FAILED' } })
  assert.equal(withStartedAnalysis(failedBriefing, started), failedBriefing)
  // 더 오래된 결과만 있으면(작업 9 이전) 시작 응답으로 바꾼다
  assert.equal(withStartedAnalysis(ended({ resultJobId: 5 }), started).aiAnalysis.data, started)
  // 브리핑에 더 새 진행 중 작업(10)이 있으면 늦게 온 작업 9 응답으로 덮지 않는다 (9 가 끝나 failedJob 은 서버가 비운다)
  const newer = ended({ runningJob: { jobId: 10, status: 'RUNNING' }, failedJob: null, resultJobId: 5 })
  assert.equal(withStartedAnalysis(newer, started), newer)
  // 진행 중 작업이 같거나 더 오래됐으면 시작 응답으로 바꾼다
  assert.equal(withStartedAnalysis(ended({ runningJob: { jobId: 9, status: 'PENDING' }, resultJobId: 5 }), started).aiAnalysis.data, started)
  assert.equal(withStartedAnalysis(ended({ runningJob: { jobId: 8, status: 'RUNNING' }, resultJobId: 5 }), started).aiAnalysis.data, started)
})
