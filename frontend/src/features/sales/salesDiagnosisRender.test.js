import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { salesSummaryQueryOptions } from './sales-queries.js'

let server, Result, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 998, sessionEpoch: 2, storeId: 997 }
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Result } = await server.ssrLoadModule('/src/features/sales/components/SalesDiagnosisResult.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

test('선택한 두 기간의 매출 API 자료로 새 진단 구성 전체를 렌더링하고 AI 근거를 보존한다', () => {
  const period = { from: '2026-12-01', to: '2026-12-01', compareFrom: '2026-11-24', compareTo: '2026-11-24' }
  const previous = Array.from({ length: 24 }, (_, hour) => ({ hour, salesAmount: hour >= 8 && hour <= 18 ? hour === 12 || hour === 13 ? 150000 : 100000 : 0, orderCount: 0 }))
  const current = previous.map((bucket) => ({ ...bucket, salesAmount: bucket.salesAmount + ([12, 13].includes(bucket.hour) ? 90000 : bucket.hour === 20 ? 60000 : 0) }))
  const client = new QueryClient()
  try {
    client.setQueryData(salesSummaryQueryOptions({}, scope, { ...period, groupBy: 'HOUR' }).queryKey, {
      receivedFrom: '2026-11-01', syncedUntil: '2026-12-04T04:00:00Z', connections: [{ status: 'ERROR' }],
      totals: { salesAmount: 1440000, orderCount: 180, averageOrderValue: 8000 }, trend: current,
      comparison: { totals: { salesAmount: 1200000, orderCount: 150, averageOrderValue: 8000 }, salesAmount: { amount: 240000, rate: 20 }, orderCount: { amount: 30, rate: 20 }, averageOrderValue: { amount: 0, rate: 0 } },
    })
    client.setQueryData(salesSummaryQueryOptions({}, scope, { from: period.compareFrom, to: period.compareTo, groupBy: 'HOUR' }).queryKey, { trend: previous })
    const result = { period: { from: period.from, to: period.to }, comparePeriod: { from: period.compareFrom, to: period.compareTo }, dataAsOf: '2026-12-02T00:00:00+09:00', causes: [{ kind: 'OBSERVED', observed: '관측된 매출 변화', basis: '저장된 집계 근거' }, { kind: 'POSSIBLE', observed: '점심 주문 증가의 영향일 수 있어요.', basis: '주문 기록을 함께 비교한 결과예요.' }], missing: ['EXPENSE_UNCONFIRMED'] }
    const html = renderToStaticMarkup(createElement(QueryClientProvider, { client }, createElement(Result, { result, period, enabled: true, stale: true })))
    for (const text of ['매출이 240,000원 늘었어요', '+20.0%', '1,440,000원', '180건', '8,000원', '어느 시간에 달라졌나요?', '매출 증가의 75%가 12~14시에 집중됐어요', '가능한 요인', '주요', '비슷함', '이렇게 판단했어요', '주문 기록을 함께 비교한 결과예요.', '원인 설명은 저장된 진단 기준']) assert.ok(html.includes(text), text)
    assert.match(html, /12\.1\(화\)/); assert.match(html, /11\.24\(화\)/)
    assert.doesNotMatch(html, /예시 데이터|강수량|25건|6mm|주문은 늘고|받은 판매:|POS 연동:|현재 매출 자료 수신 상태|시간대별 조회 자료로 계산한 참고값|함께 나타난 변화이며 확정된 원인|분석 근거 자세히|<details/)
    const observedOnly = renderToStaticMarkup(createElement(QueryClientProvider, { client }, createElement(Result, { result: { ...result, causes: [result.causes[0]] }, period, enabled: true })))
    for (const text of ['관측된 매출 변화', '저장된 집계 근거', '이렇게 판단했어요', '주문 수·객단가 변화', '150건', '180건']) assert.ok(observedOnly.includes(text), text)
    assert.doesNotMatch(observedOnly, /점심 주문 증가의 영향일 수 있어요/)
  } finally { client.clear() }
})


test('비교 기간 없는 최근 7일 진단은 화면의 하루 비교와 캐시된 비교 수치를 사용하지 않는다', () => {
  const period = { from: '2026-12-04', to: '2026-12-04', compareFrom: '2026-11-27', compareTo: '2026-11-27' }
  const result = { period: { from: '2026-11-27', to: '2026-12-03' }, comparePeriod: null, causes: [] }
  const cache = new QueryClient()
  try {
    cache.setQueryData(salesSummaryQueryOptions({}, scope, { ...result.period, groupBy: 'HOUR' }).queryKey, {
      totals: { salesAmount: 7000000, orderCount: 700, averageOrderValue: 10000 },
      // 서버의 기본 비교가 있어도 이 진단의 비교값으로 쓰지 않는다.
      comparison: { totals: { salesAmount: 123456789 }, salesAmount: { amount: 654321, rate: 999 } },
    })
    const html = renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(Result, { result, period, enabled: true })))
    assert.match(html, /7,000,000원/)
    assert.match(html, /비교 기간이 없어 비교할 수 없어요/)
    assert.match(html, /비교 불가/)
    assert.doesNotMatch(html, /123,456,789|654,321|999.0%|diagnosis-chart-title|aria-label="핵심 변화"/)
    const keys = cache.getQueryCache().getAll().map((query) => query.queryKey)
    assert.ok(!keys.some((key) => key[5] === period.compareFrom && key[6] === period.compareTo))
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})
