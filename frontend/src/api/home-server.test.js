import test from 'node:test'
import assert from 'node:assert/strict'
import { createHomeApi } from './home-server.js'

test('홈 GET 3개는 선택 매장·독립 페이지·월·반경·AbortSignal을 그대로 전송한다', async () => {
  const calls = []
  const signal = new AbortController().signal
  const api = createHomeApi(async (path, options) => { calls.push({ path, options }); return { storeId: 7 } })
  await api.getHomeOverview(7, { signal })
  await api.getHomeBriefing(7, { inventoryPage: 2, inventorySize: 5, receivingPage: 0, receivingSize: 10, signal })
  await api.getHomeCalendar(7, { year: 2026, month: 12, page: 1, size: 100, signal })
  assert.equal(calls[0].path, '/stores/7/home')
  const briefing = new URL(calls[1].path, 'http://localhost').searchParams
  assert.deepEqual(Object.fromEntries(briefing), { inventoryPage: '2', inventorySize: '5', receivingPage: '0', receivingSize: '10' })
  const calendar = new URL(calls[2].path, 'http://localhost').searchParams
  assert.deepEqual(Object.fromEntries(calendar), { year: '2026', month: '12', radiusMeters: '1000', page: '1', size: '100' })
  assert.ok(calls.every((call) => call.options.signal === signal && !call.options.body && !call.options.method))
})

test('매장 없이 요청하지 않고 권한/서버 오류를 빈 정상값으로 바꾸지 않는다', async () => {
  const failure = Object.assign(new Error('이 매장에 접근할 수 없어요.'), { status: 403 })
  const api = createHomeApi(async () => { throw failure })
  assert.throws(() => api.getHomeOverview(null), /매장을 먼저/)
  await assert.rejects(api.getHomeOverview(2), (error) => error === failure)
})

test('한 달의 모든 페이지를 합쳐 뒤쪽 공휴일이 긴 행사에 밀려 누락되지 않는다', async () => {
  const calls = []
  const api = createHomeApi(async (url, { signal }) => {
    const params = new URL(url, 'http://localhost').searchParams
    const page = Number(params.get('page'));calls.push({ page, radius: params.get('radiusMeters'), signal })
    const content = page === 0 ? [{ id: 'festival', type: 'EVENT' }] : [{ id: 'christmas', type: 'HOLIDAY' }]
    return { complete: true, entries: { content, number: page, totalPages: 2, totalElements: 2 }, sources: [] }
  })
  const signal = new AbortController().signal
  const month = await api.getHomeCalendarMonth(1, { year: 2026, month: 12, radiusMeters: 500, signal })
  assert.deepEqual(month.entries.content.map((e) => e.id), ['festival', 'christmas'])
  assert.deepEqual(calls.map((c) => c.page), [0, 1])
  assert.ok(calls.every((c) => c.radius === '500' && c.signal === signal))
})

test('페이지 조회 중 중복/누락이 생기면 불완전한 일정으로 성공 처리하지 않는다', async () => {
  const api = createHomeApi(async () => ({ entries: { content: [{ id: 'same' }], totalPages: 2, totalElements: 2 } }))
  await assert.rejects(api.getHomeCalendarMonth(1, { year: 2026, month: 12 }), /일정이 바뀌었어요/)
})

test('페이지마다 출처의 확보 상태가 달라지면 일부 성공을 전체 성공으로 합치지 않는다', async () => {
  const api = createHomeApi(async (url) => {
    const page = Number(new URL(url, 'http://localhost').searchParams.get('page'))
    return { complete: page === 0, sources: [{ source: 'KASI', available: page === 0 }], entries: { content: [{ id: String(page) }], totalPages: 2, totalElements: 2 } }
  })
  await assert.rejects(api.getHomeCalendarMonth(1, { year: 2026, month: 12 }), /일정이 바뀌었어요/)
})

test('홈 AI 분석: 시작(다시 분석) · 작업 조회 · 결정 대기 제안 목록 주소를 매장별로 만든다', async () => {
  const calls = []
  const signal = new AbortController().signal
  const api = createHomeApi(async (path, options) => { calls.push({ path, options }); return {} })
  await api.startHomeAnalysis(7)
  await api.startHomeAnalysis(7, { refresh: true })
  await api.getHomeAnalysisJob(7, 12, { signal })
  await api.getHomeSuggestions(7, { page: 1, signal })
  assert.equal(calls[0].path, '/stores/7/agent/home-analysis')
  assert.equal(calls[0].options.method, 'POST')
  assert.equal(calls[1].path, '/stores/7/agent/home-analysis?refresh=true')
  assert.equal(calls[2].path, '/stores/7/agent/jobs/12')
  assert.equal(calls[2].options.signal, signal)
  const query = new URL(calls[3].path, 'http://localhost').searchParams
  assert.deepEqual(query.getAll('type'), ['PURCHASE', 'COUPON', 'MENU'])
  assert.deepEqual(query.getAll('status'), ['PENDING', 'NEEDS_FIX'])
  assert.equal(query.get('page'), '1')
  assert.throws(() => api.startHomeAnalysis(null), /매장을 먼저/)
  assert.throws(() => api.getHomeAnalysisJob(7, null), /분석 작업/)
})
