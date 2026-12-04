import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { createSalesApi } from '../../api/sales-server.js'
import { salesSummaryQueryOptions } from './sales-queries.js'
import { selectOverviewDate, overviewComparison } from './overviewModel.js'

const root = fileURLToPath(new URL('../../../', import.meta.url))
let server, Types, Chart
before(async () => {
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Types } = await server.ssrLoadModule('/src/features/sales/components/SalesOrderTypes.jsx'))
  ;({ default: Chart } = await server.ssrLoadModule('/src/features/sales/components/SalesOverviewChart.jsx'))
})
after(async () => { await server?.close() })

test('달력 두 클릭 → 기간·매장별 API 조회 → 실제 판매 유형·추이 렌더링', async () => {
  const first = selectOverviewDate({ next: 'from' }, '2026-12-01')
  const selected = selectOverviewDate(first, '2026-12-03')
  const range = { from: selected.from, to: selected.to }
  const compare = overviewComparison(range, 'CUSTOM')
  const params = { ...range, groupBy: 'DAY', compareFrom: compare.from, compareTo: compare.to }
  let requested
  const response = { ...range, totals: { salesAmount: 6000, orderCount: 3 }, overview: { receivedDays: 3, orderTypes: [{ type: 'DINE_IN', orderCount: 2, share: 66.7 }, { type: 'TAKEOUT', orderCount: 1, share: 33.3 }] }, trend: [{ start: '2026-12-01', salesAmount: 6000, orderCount: 3 }, { start: '2026-12-02', salesAmount: null, orderCount: null }, { start: '2026-12-03', salesAmount: 0, orderCount: 0 }] }
  const api = createSalesApi(async (path) => { requested = path; return response })
  const client = new QueryClient()
  try {
    const data = await client.fetchQuery(salesSummaryQueryOptions(api, { memberId: 1, sessionEpoch: 7, storeId: 3 }, params))
    assert.match(requested, /^\/stores\/3\/sales\/summary\?/)
    assert.match(requested, /from=2026-12-01&to=2026-12-03/)
    const types = renderToStaticMarkup(createElement(Types, { data }))
    assert.match(types, /66.7% · 2건/)
    assert.match(types, /포장/)
    assert.match(types, /33.3% · 1건/)
    assert.doesNotMatch(types, /취소|할인|목업/)
    const chart = renderToStaticMarkup(createElement(Chart, { data, trend: data, view: 'DAY' }))
    assert.match(chart, /6,000원/)
    assert.match(chart, /12.2 —/)
    assert.match(chart, /12.3 0원/)
    assert.match(chart, /<path[^>]+d="M [^"]*M /)
  } finally { client.clear() }
})

test('배달·미확인 유형은 숨기거나 매장/포장으로 바꾸지 않고 미수신은 0건으로 꾸미지 않는다', () => {
  const html = renderToStaticMarkup(createElement(Types, { data: { from: '2026-12-03', to: '2026-12-03', overview: { receivedDays: 1, orderTypes: [{ type: 'DELIVERY', orderCount: 1, share: 50 }, { type: 'UNKNOWN', orderCount: 1, share: 50 }] } } }))
  assert.match(html, /배달/)
  assert.match(html, /미확인/)
  const missing = renderToStaticMarkup(createElement(Types, { data: { overview: { orderTypes: [] } } }))
  assert.match(missing, /확인할 수 없어요/)
  assert.doesNotMatch(missing, /0건/)
})

test('평균 그래프는 서버 평균값을 쓰고 연도별은 비교·현재 합계를 그대로 표시한다', () => {
  const data = { from: '2026-01-01', to: '2026-12-03', totals: { salesAmount: 123400, orderCount: 10 }, comparison: { to: '2025-12-03', totals: { salesAmount: null, orderCount: null } }, overview: { weekdayAverages: [{ weekday: 1, salesAmount: 123, orderCount: 0.3 }] } }
  const average = renderToStaticMarkup(createElement(Chart, { data, view: 'WEEKDAY' }))
  assert.match(average, /월요일 123원/)
  assert.match(average, /0.3건/)
  const year = renderToStaticMarkup(createElement(Chart, { data, view: 'YEAR' }))
  assert.match(year, /2025년 —/)
  assert.match(year, /2026년 123,400원/)
})

test('시간대·시간대별 평균의 기본 강조는 최고값 한 막대이며 마지막 0원 막대는 회색이다', () => {
  const buckets = [{ hour: 0, salesAmount: 2000, orderCount: 1 }, { hour: 1, salesAmount: 5000, orderCount: 2 }, { hour: 2, salesAmount: 0, orderCount: 0 }]
  for (const view of ['HOUR', 'HOUR_AVERAGE']) {
    const html = renderToStaticMarkup(createElement(Chart, { view, trend: { trend: buckets }, data: { overview: { hourAverages: buckets } } }))
    assert.equal((html.match(/bg-\[#2879f5\]/g) ?? []).length, 1)
    assert.match(html, /aria-label="01:00 5,000원"[^]*?data-chart-bar[^>]+bg-\[#2879f5\]/)
    assert.match(html, /aria-label="02:00 0원"[^]*?data-chart-bar[^>]+bg-\[#d5d8dd\]/)
  }
})


test('오늘이 포함된 매출 조회는 여섯 지표를 같은 응답으로 1분마다 갱신한다', () => {
  const today = new Intl.DateTimeFormat('sv-SE', { timeZone: 'Asia/Seoul' }).format(new Date())
  const scope = { memberId: 1, sessionEpoch: 1, storeId: 1 }
  assert.equal(salesSummaryQueryOptions({}, scope, { from: today, to: today, groupBy: 'HOUR' }).refetchInterval, 60_000)
  assert.equal(salesSummaryQueryOptions({}, scope, { from: '2026-01-01', to: '2026-01-02', groupBy: 'DAY' }).refetchInterval, false)
})
