import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { createSalesApi } from '../../api/sales-server.js'
import { overviewComparison, overviewComparisonCaption } from './overviewModel.js'

let server, Summary
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Summary } = await server.ssrLoadModule('/src/features/sales/components/SalesOverviewSummary.jsx'))
})
after(async () => { await server?.close() })

const range = { from: '2026-12-02', to: '2026-12-02' }
const response = () => ({ ...range, totals: { salesAmount: 1306500, orderCount: 156, averageOrderValue: 8375 },
  comparison: { from: '2026-11-25', to: '2026-11-25', totals: { salesAmount: 1238500, orderCount: 144, averageOrderValue: 8601 } },
  payments: { totals: { status: 'RECEIVED', paymentAmount: 1306500, refundAmount: 8500 }, comparison: { from: '2026-11-25', to: '2026-11-25', totals: { status: 'RECEIVED', paymentAmount: 1238500, refundAmount: 26000 } } } })

test('일간·달력 하루 지정 → 같은 전주 날짜 API 조회 → 모든 수치 카드의 비교 기준 표시', async () => {
  const requests = []
  const api = createSalesApi(async (url) => { requests.push(new URL(url, 'https://example.test')); return response() })
  for (const mode of ['DAY', 'CUSTOM']) {
    const compare = overviewComparison(range, mode)
    const data = await api.getSalesSummary(11, { ...range, groupBy: 'HOUR', compareFrom: compare.from, compareTo: compare.to })
    const html = renderToStaticMarkup(createElement(Summary, { data, loading: false, comparisonCaption: overviewComparisonCaption(range, mode) }))
    assert.equal((html.match(/지난주 같은 요일\(11\.25\)/g) ?? []).length, 5)
    assert.match(html, /지난주 같은 요일\(11\.25\) 1,238,500원/)
    assert.match(html, /지난주 같은 요일\(11\.25\) 144건/)
    assert.match(html, /지난주 같은 요일\(11\.25\) 26,000원/)
    assert.doesNotMatch(html, /circle-help|비교 기간 /)
  }
  for (const request of requests) {
    assert.equal(request.searchParams.get('compareFrom'), '2026-11-25')
    assert.equal(request.searchParams.get('compareTo'), '2026-11-25')
  }
})

test('새 비교 날짜 표시에서도 결제 미수신을 0원이나 판매 합계로 대체하지 않는다', () => {
  const data = response()
  data.payments.totals = { status: 'NOT_RECEIVED', paymentAmount: null, refundAmount: null }
  const html = renderToStaticMarkup(createElement(Summary, { data, loading: false, comparisonCaption: overviewComparisonCaption(range, 'CUSTOM') }))
  const payment = html.match(/<section aria-label="총 결제금액"[\s\S]*?<\/section>/)?.[0] ?? ''
  assert.match(payment, /확인 불가/)
  assert.match(payment, /결제 내역을 아직 받지 못했어요/)
  assert.doesNotMatch(payment, /1,306,500원|>0원</)
})
