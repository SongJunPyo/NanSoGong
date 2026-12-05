import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { FUNDS_INPUT } from './fundsPlanModel.js'
import { financeCalendarRange } from './financeModel.js'
import { cashflowQueryOptions } from '../sales/cashflow-queries.js'

let server, Content, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 994, sessionEpoch: 2, storeId: 993 }
const today = '2026-12-04'
const inputKey = (days) => ['finance', 'funds-plan', scope.memberId, scope.sessionEpoch, scope.storeId, today, { ...FUNDS_INPUT, days }]
const cashflowKey = cashflowQueryOptions({}, scope, financeCalendarRange('2026-12')).queryKey
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ FinanceContent: Content } = await server.ssrLoadModule('/src/features/finance/pages/FinancePage.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

function funds(days, includedAccounts = 2) {
  const calendar = Array.from({ length: days }, (_, index) => {
    const date = new Date(`${today}T00:00:00Z`); date.setUTCDate(date.getUTCDate() + index)
    return { date: date.toISOString().slice(0, 10), settlement: index ? (index + 1) * 1000 : 12000, estimatedReceipt: 0, expense: index ? 0 : 3000, balance: null }
  })
  return { source: 'STORE_RECORDS', asOfDate: today, through: calendar.at(-1).date, days, includedAccounts,
    settlements: { todayAmount: 12000, todayCount: 1, weekAmount: 25000, weekCount: 2, missingScheduleCount: 0, overdueCount: 0, overdueAmount: 0, entries: [] },
    projection: { status: 'NEEDS_BALANCE' }, calendar, expenses: [], notices: [], undatedExpenses: 0 }
}
const client = () => new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } })
const render = (cache) => renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(MemoryRouter, { initialEntries: ['/finance/funds'] }, createElement(Content, { today }))))
function seedRecords(cache, known = true) {
  cache.setQueryData(cashflowKey, { ...financeCalendarRange('2026-12'), inAmount: known ? 999999 : null, outAmount: known ? 0 : null, origin: { source: 'DEMO', demoThrough: '2026-12-31' },
    receivedFrom: '2026-12-01', syncedUntil: '2026-12-31T00:00:00+09:00', connections: [],
    days: Array.from({ length: 31 }, (_, index) => ({ date: `2026-12-${String(index + 1).padStart(2, '0')}`, inAmount: known ? 999999 : null, outAmount: known ? 0 : null, netAmount: known ? 999999 : null })) })
}

test('요약 카드와 펼친 달력은 실제 조회 값을 연결하고 7일 밖의 30일 계획·기록 출처를 보존한다', () => {
  const cache = client()
  try {
    cache.setQueryData(inputKey(7), funds(7)); cache.setQueryData(inputKey(30), funds(30)); seedRecords(cache)
    const html = render(cache)
    for (const text of ['자금현황', '오늘 입금 예정', '이번 주 남은 입금', '부족 자금 확인', '정산 계좌 2곳 집계 중', '오늘 포함', '25,000원', '지출 일정 추가/수정', '필요할 때 보는 금융 안내', '예시 입출금 자료']) assert.ok(html.includes(text), text)
    assert.match(html, /aria-expanded="true"/)
    assert.ok(html.includes('12월 20일 (일) 입금 예정 17,000원'))
    const selected = html.match(/<section aria-label="선택 날짜 자금 요약"[\s\S]*?<\/section>/)?.[0] ?? ''
    assert.match(selected, /순흐름 \(예정\) \+9,000원/)
    assert.doesNotMatch(selected, /999,999원/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('집계 계좌가 없으면 계좌 선택을 한 곳에서만 제공한다', () => {
  const cache = client()
  try {
    cache.setQueryData(inputKey(7), funds(7, 0)); cache.setQueryData(inputKey(30), funds(30, 0)); seedRecords(cache)
    const html = render(cache)
    assert.match(html, /자금 흐름 캘린더를 확인하려면 계좌를 선택해 주세요/)
    assert.match(html, />계좌 선택</)
    assert.doesNotMatch(html, />정산 계좌 관리</)
  } finally { cache.clear() }
})

test('자금 계획 조회 실패·입출금 미수신을 0원 예정이나 0원 순흐름으로 표시하지 않는다', () => {
  const cache = client()
  try {
    for (const days of [7, 30]) cache.getQueryCache().build(cache, { queryKey: inputKey(days) }).setState({ status: 'error', error: new Error('자금 계획 조회 실패') })
    seedRecords(cache, false)
    const html = render(cache)
    assert.match(html, /자금 계획 조회 실패/)
    assert.match(html, /자금 안내 다시 조회/)
    assert.match(html, /예정 내역 다시 조회/)
    const selected = html.match(/<section aria-label="선택 날짜 자금 요약"[\s\S]*?<\/section>/)?.[0] ?? ''
    assert.match(selected, /확인 불가/)
    assert.doesNotMatch(selected, /0원/)
  } finally { cache.clear() }
})
