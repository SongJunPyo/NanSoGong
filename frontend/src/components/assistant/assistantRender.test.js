import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { salesDefaultRange } from '../../features/sales/salesModel.js'
import { overviewComparison } from '../../features/sales/overviewModel.js'
import { todayDateKey } from '../../utils/format.js'
import { analysisDefaultRange, analysisPeriod } from '../../features/sales/salesAnalysisModel.js'
import { salesAnalysisQueryOptions } from '../../features/sales/sales-queries.js'

let server
let Assistant
let SalesPage
let SalesAiAnalysisSection
let authInitial, selectionInitial, previousAuth, previousStoreId
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Assistant } = await server.ssrLoadModule('/src/components/assistant/AiFeatureAssistant.jsx'))
  ;({ default: SalesPage } = await server.ssrLoadModule('/src/features/sales/pages/SalesPage.jsx'))
  ;({ default: SalesAiAnalysisSection } = await server.ssrLoadModule('/src/features/sales/components/SalesAiAnalysisSection.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState()
  selectionInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }
  previousStoreId = selectionInitial.storeId
  Object.assign(authInitial, { user: { memberId: 999 }, sessionEpoch: 1 })
  selectionInitial.storeId = 999
})
after(async () => { Object.assign(authInitial, previousAuth); selectionInitial.storeId = previousStoreId; await server?.close() })

test('실제 홈 도우미는 접힌 좌우 이미지 버튼과 이동 안내를 제공한다', () => {
  const html = renderToStaticMarkup(createElement(MemoryRouter, { initialEntries: ['/'] }, createElement(Assistant)))
  assert.doesNotMatch(html, /assistant-bubble/)
  assert.match(html, /aria-label="AI 기능 도우미 열기"/)
  assert.match(html, /aria-expanded="false"/)
  assert.match(html, /ai-assistant-dock-right\.png/)
  assert.match(html, /ai-assistant-dock-left\.png/)
  assert.match(html, /방향키로도 위치를 조절/)
  assert.match(html, /aria-label="AI 기능 도우미 숨기기"/)
})

test('금융 직접 진입의 실제 도우미 렌더러는 말풍선 없이 작은 마스코트만 표시한다', () => {
  const html = renderToStaticMarkup(createElement(MemoryRouter, { initialEntries: ['/finance'] }, createElement(Assistant)))
  assert.match(html, /aria-label="AI 기능 도우미 열기"/)
  assert.match(html, /aria-expanded="false"/)
  assert.doesNotMatch(html, /assistant-bubble|AI 기능을 골라보세요!/)
})

test('매출 조회가 실패해도 도우미의 목적지 앵커와 오류·재조회 경로를 유지한다', () => {
  const range = salesDefaultRange(todayDateKey())
  const compare = overviewComparison(range, 'DAY')
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } })
  try {
    client.getQueryCache().build(client, { queryKey: ['sales', 'summary', 999, 1, 999, range.from, range.to, 'HOUR', compare.from, compare.to] })
      .setState({ status: 'error', error: new Error('매출 조회 실패'), data: undefined })
    const html = renderToStaticMarkup(createElement(QueryClientProvider, { client }, createElement(MemoryRouter, { initialEntries: ['/finance'] }, createElement(SalesPage))))
    assert.equal((html.match(/id="ai-sales-analysis"/g) ?? []).length, 1)
    assert.match(html, /id="ai-sales-analysis" tabindex="-1"/)
    assert.match(html, /매출 조회 실패/)
    assert.match(html, /다시 조회/)
  } finally { client.clear() }
})

test('저장된 분석은 자료가 바뀌어도 표시하며 재분석 생성 버튼을 제공하지 않는다', () => {
  const today = todayDateKey()
  const period = analysisPeriod(analysisDefaultRange(today), today)
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } })
  const options = salesAnalysisQueryOptions({}, { memberId: 999, sessionEpoch: 1, storeId: 999 }, period)
  client.setQueryData(options.queryKey, {
    resultJobId: 101, stale: true, runningJob: null,
    result: { dataAsOf: `${period.to}T12:00:00+09:00`, period: { from: period.from, to: period.to },
      comparePeriod: { from: period.compareFrom, to: period.compareTo },
      causes: [{ kind: 'OBSERVED', observed: '저장된 원인 진단', basis: '저장 당시 자료' }], actions: [], missing: [] },
  })
  try {
    const html = renderToStaticMarkup(createElement(QueryClientProvider, { client }, createElement(MemoryRouter, { initialEntries: ['/sales/costs'] }, createElement(SalesAiAnalysisSection))))
    assert.match(html, /저장된 원인 진단/)
    assert.match(html, /분석한 뒤 매출 · 비용 자료가 바뀌었어요/)
    assert.doesNotMatch(html, /AI로 원인 분석하기|다시 분석하기/)
  } finally { client.clear() }
})
