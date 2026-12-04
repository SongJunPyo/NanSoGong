import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient } from '@tanstack/react-query'
import { createSalesApi } from './sales-server.js'
import { createApiTransport } from './auth-transport.js'
import { cashflowQueryOptions, cashflowTransactionsQueryOptions } from '../features/sales/cashflow-queries.js'
import { salesAnalysisJobQueryOptions, salesAnalysisQueryOptions, salesCalendarExpensesQueryOptions, salesCalendarQueryOptions, salesCostsQueryOptions, salesDayQueryOptions, salesProfitQueryOptions, salesSummaryQueryOptions } from '../features/sales/sales-queries.js'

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

test('매출 조회 HTTP 흐름: 기간 합계 · 캘린더 · 하루 상세 주소와 파라미터, 받지 못한 날 null 보존', async () => {
  const calls = []
  const summary = { from: '2026-11-01', to: '2026-11-30', groupBy: 'WEEK',
    totals: { salesAmount: null, orderCount: null, averageOrderValue: null, discountAmount: null, canceledAmount: null },
    comparison: { from: '2026-10-01', to: '2026-10-30', totals: { salesAmount: 0, orderCount: 0, averageOrderValue: null }, salesAmount: { amount: null, rate: null } },
    trend: [{ start: '2026-10-27', hour: null, salesAmount: null, orderCount: null }], receivedFrom: null, syncedUntil: null, connections: [] }
  const calendar = { month: '2026-11', salesAmount: 1200, orderCount: 3,
    days: [{ date: '2026-11-01', salesAmount: 0, orderCount: 0, cumulativeSalesAmount: 0 }, { date: '2026-11-02', salesAmount: null, orderCount: null, cumulativeSalesAmount: null }] }
  const day = { date: '2026-11-02', totals: { salesAmount: null }, previousDay: { salesAmount: { amount: null, rate: null } }, hours: [] }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      return { ok: true, status: 200, json: async () => (url.includes('/summary?') ? summary : url.includes('/calendar?') ? calendar : day) }
    } })
  const api = createSalesApi(transport.request)
  const cache = new QueryClient()
  try {
    const params = { ...range, groupBy: 'WEEK', compareFrom: '2026-10-01', compareTo: '2026-10-30' }
    assert.deepEqual(await cache.fetchQuery(salesSummaryQueryOptions(api, scope, params)), summary)
    assert.deepEqual(await cache.fetchQuery(salesCalendarQueryOptions(api, scope, '2026-11')), calendar)
    assert.deepEqual(await cache.fetchQuery(salesDayQueryOptions(api, scope, '2026-11-02')), day)
    await api.getSalesSummary(11, range)
    assert.deepEqual(calls.map((call) => call.url), [
      '/api/stores/11/sales/summary?from=2026-11-01&to=2026-11-30&groupBy=WEEK&compareFrom=2026-10-01&compareTo=2026-10-30',
      '/api/stores/11/sales/calendar?month=2026-11',
      '/api/stores/11/sales/days/2026-11-02',
      '/api/stores/11/sales/summary?from=2026-11-01&to=2026-11-30&groupBy=DAY',
    ])
    for (const { options } of calls) {
      assert.equal(options.headers.Authorization, 'Bearer test-access')
      assert.equal(options.body, undefined)
    }
    assert.equal(calendar.days[1].salesAmount, null)
    assert.equal(calendar.days[0].salesAmount, 0)
  } finally { cache.clear() }
})

test('매출 조회 실패는 서버 메시지를 그대로 유지한다', async () => {
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async () => ({ ok: false, status: 400, json: async () => ({ message: '기간은 366일까지입니다', code: 'BAD_REQUEST' }) }) })
  await assert.rejects(createSalesApi(transport.request).getSalesCalendar(11, '2026-11'), { message: '기간은 366일까지입니다', status: 400 })
})

test('매출 캐시는 회원 · 세션 · 매장 · 조건별로 나누고, 잘못된 입력은 서버에 보내지 않는다', () => {
  const api = createSalesApi(() => assert.fail('잘못된 입력으로 요청하면 안 됨'))
  const params = { ...range, groupBy: 'DAY', compareFrom: '2026-10-01', compareTo: '2026-10-30' }
  const base = salesSummaryQueryOptions(api, scope, params).queryKey
  for (const changed of [{ memberId: 8 }, { sessionEpoch: 3 }, { storeId: 12 }]) {
    assert.notDeepEqual(salesSummaryQueryOptions(api, { ...scope, ...changed }, params).queryKey, base)
    assert.notDeepEqual(salesCalendarQueryOptions(api, { ...scope, ...changed }, '2026-11').queryKey, salesCalendarQueryOptions(api, scope, '2026-11').queryKey)
    assert.notDeepEqual(salesDayQueryOptions(api, { ...scope, ...changed }, '2026-11-02').queryKey, salesDayQueryOptions(api, scope, '2026-11-02').queryKey)
  }
  for (const changed of [{ from: '2026-11-02' }, { groupBy: 'WEEK' }, { compareFrom: '2026-09-30' }]) {
    assert.notDeepEqual(salesSummaryQueryOptions(api, scope, { ...params, ...changed }).queryKey, base)
  }
  assert.equal(salesSummaryQueryOptions(api, { ...scope, storeId: null }, params).enabled, false)
  assert.equal(salesDayQueryOptions(api, scope, null).enabled, false)
  assert.throws(() => api.getSalesSummary(11, { from: '2024-01-01', to: '2025-01-01' }), /366/)
  assert.throws(() => api.getSalesSummary(11, { ...range, groupBy: 'YEAR' }), /단위/)
  assert.throws(() => api.getSalesSummary(11, { ...range, compareFrom: '2026-10-01' }), /비교 기간/)
  assert.throws(() => api.getSalesCalendar(11, '2026-13'), /달/)
  assert.throws(() => api.getSalesDay(11, '2026-02-30'), /날짜/)
  assert.throws(() => api.getSalesDay(null, '2026-11-02'), /매장/)
})

test('원가율 · 예상 이익: 기간으로 조회하고 확인 불가(null)와 손실(음수)을 그대로 둔다', async () => {
  const calls = []
  const costs = { ...range, costRate: null, totalCost: null, material: { amount: null, confirmedAmount: 2850 }, categories: [] }
  const profit = { ...range, expectedProfit: -12850, profitRate: null, status: 'EXPENSES_UNCONFIRMED', expenses: [] }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      return { ok: true, status: 200, json: async () => (url.includes('/profit?') ? profit : costs) }
    } })
  const api = createSalesApi(transport.request)
  const cache = new QueryClient()
  try {
    assert.deepEqual(await cache.fetchQuery(salesCostsQueryOptions(api, scope, range)), costs)
    assert.deepEqual(await cache.fetchQuery(salesProfitQueryOptions(api, scope, range)), profit)
    assert.equal(calls[0].url, '/api/stores/11/sales/costs?from=2026-11-01&to=2026-11-30')
    assert.equal(calls[1].url, '/api/stores/11/sales/profit?from=2026-11-01&to=2026-11-30')
    assert.deepEqual(salesProfitQueryOptions(api, scope, range).queryKey, ['sales', 'profit', 7, 2, 11, '2026-11-01', '2026-11-30'])
  } finally { cache.clear() }
  assert.throws(() => api.getSalesProfit(11, { from: '2026-11-30', to: '2026-11-01' }), /종료일은 시작일보다 빠를 수 없어요/)
})

test('재무 캘린더 운영 비용: 달로 조회하고, 비용을 고치면 함께 갱신되도록 costs 캐시 아래에 둔다', async () => {
  const calls = []
  const expenses = { month: '2026-11', total: 100000, unconfirmed: [{ month: '2026-11-01', category: 'RENT', status: 'UNCONFIRMED' }],
    days: [{ date: '2026-11-01', amount: 3333, items: [{ expenseId: 5, category: 'UTILITY', allocation: 'EVEN', amount: 100000,
      periodStart: '2026-11-01', periodEnd: '2026-11-30', memo: null, appliedAmount: 3333 }] }, { date: '2026-11-02', amount: 0, items: [] }] }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      return { ok: true, status: 200, json: async () => expenses }
    } })
  const api = createSalesApi(transport.request)
  const cache = new QueryClient()
  try {
    assert.deepEqual(await cache.fetchQuery(salesCalendarExpensesQueryOptions(api, scope, '2026-11')), expenses)
    assert.equal(calls[0].url, '/api/stores/11/sales/calendar/expenses?month=2026-11')
    assert.equal(calls[0].options.headers.Authorization, 'Bearer test-access')
    // expenseMutationOptions 가 비용 변경 뒤 갱신하는 키 ['sales', 'costs', 회원, 세션, 매장] 로 시작한다
    assert.deepEqual(salesCalendarExpensesQueryOptions(api, scope, '2026-11').queryKey.slice(0, 5), ['sales', 'costs', 7, 2, 11])
    assert.notDeepEqual(salesCalendarExpensesQueryOptions(api, scope, '2026-11').queryKey, salesCostsQueryOptions(api, scope, range).queryKey)
  } finally { cache.clear() }
  for (const changed of [{ memberId: 8 }, { sessionEpoch: 3 }, { storeId: 12 }]) {
    assert.notDeepEqual(salesCalendarExpensesQueryOptions(api, { ...scope, ...changed }, '2026-11').queryKey,
      salesCalendarExpensesQueryOptions(api, scope, '2026-11').queryKey)
  }
  assert.equal(salesCalendarExpensesQueryOptions(api, scope, null).enabled, false)
  assert.throws(() => createSalesApi(() => assert.fail('잘못된 달은 보내지 않음')).getSalesCalendarExpenses(11, '2026-13'), /달/)
  assert.throws(() => createSalesApi(() => assert.fail('매장이 없으면 보내지 않음')).getSalesCalendarExpenses(null, '2026-11'), /매장/)
})

test('매출 AI 분석 HTTP 흐름: 시작 → 작업 조회 → 결과 조회, 비교 기간을 함께 보내고 stale · 제안 상태를 그대로 둔다', async () => {
  const calls = []
  const period = { from: '2026-11-01', to: '2026-11-30', compareFrom: '2026-10-01', compareTo: '2026-10-30' }
  const job = { jobId: 41, jobType: 'OPERATIONS_ANALYSIS', status: 'SUCCEEDED', currentStep: null, errorCode: null }
  const analysis = { result: { dataAsOf: '2026-12-01T09:00:00+09:00', period: { from: '2026-11-01', to: '2026-11-30' }, comparePeriod: { from: '2026-10-01', to: '2026-10-30' },
    causes: [{ observed: '주말 매출이 줄었습니다', basis: '10월 같은 요일 평균 대비', kind: 'OBSERVED' }],
    actions: [{ type: 'COUPON', title: '평일 쿠폰 검토', reason: '평일 매출 감소', suggestionId: 123, suggestionStatus: 'APPROVED' }], missing: ['SALES_NOT_RECEIVED'] },
  resultJobId: 41, resultFinishedAt: '2026-12-01T00:05:00Z', runningJob: null, stale: true }
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async (url, options) => {
      calls.push({ url, options })
      const body = options.method === 'POST' ? { ...job, status: 'PENDING' } : url.includes('/agent/jobs/') ? job : analysis
      return { ok: true, status: options.method === 'POST' ? 202 : 200, json: async () => body }
    } })
  const api = createSalesApi(transport.request)
  const cache = new QueryClient()
  try {
    assert.equal((await api.startSalesAnalysis(11, period)).jobId, 41)
    assert.equal(calls[0].url, '/api/stores/11/agent/sales-analysis')
    assert.deepEqual(JSON.parse(calls[0].options.body), period)
    assert.equal((await cache.fetchQuery(salesAnalysisJobQueryOptions(api, scope, 41, ['SUCCEEDED']))).status, 'SUCCEEDED')
    assert.equal(calls[1].url, '/api/stores/11/agent/jobs/41')
    assert.deepEqual(await cache.fetchQuery(salesAnalysisQueryOptions(api, scope, period)), analysis)
    assert.equal(calls[2].url, '/api/stores/11/agent/sales-analysis?from=2026-11-01&to=2026-11-30&compareFrom=2026-10-01&compareTo=2026-10-30')
  } finally { cache.clear() }
})

test('매출 AI 분석: 캐시는 회원 · 세션 · 매장 · 기간 · 비교 기간별, 잘못된 기간 · 반쪽 비교 기간은 보내지 않는다', () => {
  const api = createSalesApi(() => assert.fail('잘못된 입력으로 요청하면 안 됨'))
  const period = { from: '2026-11-01', to: '2026-11-30', compareFrom: '2026-10-01', compareTo: '2026-10-30' }
  const base = salesAnalysisQueryOptions(api, scope, period)
  for (const changed of [{ memberId: 8 }, { sessionEpoch: 3 }, { storeId: 12 }]) {
    assert.notDeepEqual(salesAnalysisQueryOptions(api, { ...scope, ...changed }, period).queryKey, base.queryKey)
  }
  assert.notDeepEqual(salesAnalysisQueryOptions(api, scope, { ...period, compareFrom: '2026-10-02' }).queryKey, base.queryKey)
  assert.equal(salesAnalysisQueryOptions(api, { ...scope, storeId: null }, period).enabled, false)
  assert.equal(salesAnalysisJobQueryOptions(api, scope, null, []).enabled, false)
  assert.throws(() => api.startSalesAnalysis(11, { from: '2026-11-30', to: '2026-11-01' }))
  assert.throws(() => api.getSalesAnalysis(11, { ...period, compareTo: null }), /함께/)
  assert.throws(() => api.startSalesAnalysis(null, period), /매장/)
})

test('매출 AI 분석 시작 실패(미연결 503)는 서버 문구를 그대로 준다', async () => {
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async () => ({ ok: false, status: 503, json: async () => ({ code: 'REQUEST_FAILED', message: 'AI 서비스에 연결하지 못했어요' }) }) })
  await assert.rejects(createSalesApi(transport.request).startSalesAnalysis(11, { from: '2026-11-01', to: '2026-11-30' }),
    { message: 'AI 서비스에 연결하지 못했어요', status: 503 })
})


test('단계별 매출 진단은 이전 Spring에 없는 전용 경로로만 시작·조회한다', async () => {
  const calls = []
  const api = createSalesApi(async (path, options) => { calls.push({ path, options }); return {} })
  const range = { from: '2026-11-01', to: '2026-11-07' }
  for (const stage of ['DIAGNOSIS', 'ACTIONS']) {
    const period = { ...range, stage, ...(stage === 'ACTIONS' ? { actionTypes: ['MENU'], diagnosisJobId: 42 } : {}) }
    await api.startSalesAnalysis(11, period)
    await api.getSalesAnalysis(11, period)
  }
  assert.ok(calls.every(call => call.path.startsWith('/stores/11/agent/sales-analysis/staged')))
  assert.equal(JSON.parse(calls[2].options.body).diagnosisJobId, 42)
  const missingCalls = []
  const oldServer = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 2 }),
    fetcher: async (url) => { missingCalls.push(url); return { ok: false, status: 404, json: async () => ({ code: 'NOT_FOUND', message: '없는 경로' }) } } })
  await assert.rejects(createSalesApi(oldServer.request).startSalesAnalysis(11, { ...range, stage: 'DIAGNOSIS' }), { status: 404 })
  assert.deepEqual(missingCalls, ['/api/stores/11/agent/sales-analysis/staged'])
})
