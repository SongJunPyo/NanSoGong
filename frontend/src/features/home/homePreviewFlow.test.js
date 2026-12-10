import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { createInventoryApi } from '../../api/inventory-server.js'
import { homeShortagesQueryOptions, homeSuggestionsQueryOptions, homeSuggestionTypeQueryOptions } from './homeQueries.js'
import { createHomeApi } from '../../api/home-server.js'
import { HOME_PREVIEW_LIMIT } from './homeAnalysisModel.js'

const scope = { memberId: 996, sessionEpoch: 2, storeId: 995 }
let server, Briefing, Suggestions, SalesCard, authInitial, storeInitial, previousAuth, previousStore
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Briefing } = await server.ssrLoadModule('/src/components/home/HomeBriefing.jsx'))
  ;({ default: Suggestions } = await server.ssrLoadModule('/src/features/home/pages/SuggestionsPage.jsx'))
  ;({ default: SalesCard } = await server.ssrLoadModule('/src/components/home/HomeSalesCard.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

const page = (content, totalElements = content.length) => ({ content, totalElements, totalPages: 1, number: 0, last: true })
const section = (data) => ({ available: true, data })
const tasks = Array.from({ length: HOME_PREVIEW_LIMIT + 1 }, (_, i) => ({ title: `운영 제안 ${i + 1}`, type: ['PURCHASE', 'MENU', 'COUPON', 'MENU'][i % 4], suggestionId: i + 1, urgency: 'NORMAL', reason: '근거는 상세에서 확인' }))
const briefing = (result = { tasks }, suggestions = page(tasks.map((task) => ({ ...task, suggestionType: task.type })))) => ({
  aiAnalysis: section({ result }), suggestions: section(suggestions), receiving: section(page([])),
})
const render = (cache, data) => renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(MemoryRouter, null, createElement(Briefing, {
  query: { data }, onReceivingPage: () => {},
}))))
const seedSuggestions = (cache, suggestions = []) => {
  for (const type of ['PURCHASE', 'MENU', 'COUPON']) cache.setQueryData(homeSuggestionTypeQueryOptions({}, scope, type).queryKey, page(suggestions.filter((item) => item.suggestionType === type)))
}
const client = () => {
  const cache = new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false, gcTime: Infinity } } })
  seedSuggestions(cache)
  return cache
}

test('홈 매출은 매출 현황과 같은 전주 하루 전체 기준만 표시하고 다른 기준·비교 불가를 대체하지 않는다', () => {
  const cache = client()
  const sales = { totals: { salesAmount: 20000 }, comparison: { salesAmount: { amount: 10000, rate: 100 } } }
  const renderSales = (comparisonBasis, data = sales) => renderToStaticMarkup(createElement(QueryClientProvider, { client: cache },
    createElement(MemoryRouter, null, createElement(SalesCard, { home: { data: { comparisonBasis, sales: section(data) } } }))))
  try {
    assert.match(renderSales('SAME_WEEKDAY_LAST_WEEK_FULL_DAY'), /\+100\.0%/)
    for (const basis of ['SAME_WEEKDAY_LAST_WEEK_SAME_TIME', undefined]) {
      const html = renderSales(basis)
      assert.match(html, /비교 불가/)
      assert.doesNotMatch(html, /100\.0%/)
    }
    const noBaseline = renderSales('SAME_WEEKDAY_LAST_WEEK_FULL_DAY', {
      ...sales, comparison: { salesAmount: { amount: 20000, rate: null } },
    })
    assert.match(noBaseline, /비교 불가/)
    assert.doesNotMatch(noBaseline, /0\.0%/)
  } finally { cache.clear() }
})

test('부족 필터 API 조회 → 발주·메뉴·쿠폰 세 줄 → 검토 링크, 금융 안내 제외', async () => {
  const cache = client()
  const paths = []
  const api = createInventoryApi(async (path) => { paths.push(path); return page([{ name: '당근' }, { name: '딸기' }], 3) })
  try {
    await cache.fetchQuery(homeShortagesQueryOptions(api, scope))
    const requested = new URL(paths[0], 'http://localhost')
    assert.equal(requested.pathname, `/stores/${scope.storeId}/inventory-items/stocks`)
    assert.deepEqual(requested.searchParams.getAll('status'), ['SHORTAGE'])
    assert.equal(requested.searchParams.get('size'), '2')
    seedSuggestions(cache, briefing().suggestions.data.content)
    const html = render(cache, briefing())
    assert.match(html, /AI 운영 제안/)
    assert.equal((html.match(/title="운영 제안 /g) ?? []).length, HOME_PREVIEW_LIMIT - 1)
    assert.equal((html.match(/<li(?:\s|>)/g) ?? []).length, 3)
    assert.doesNotMatch(html, /운영 제안 4|근거는 상세에서 확인|우리 매장 현황|확인 대상이 없어요|AI 운영 분석|분석 시작/)
    assert.match(html, /당근, 딸기 외 1개 부족/)
    assert.doesNotMatch(html, /금융|입금 확인|href="\/finance\/funds"/)
    assert.match(html, /href="\/inventory\?status=SHORTAGE"/)
    const purchaseRow = html.match(/<li[^>]*>[\s\S]*?<\/li>/)?.[0] ?? ''
    assert.match(purchaseRow, /긴급/)
    assert.match(purchaseRow, /당근, 딸기 외 1개 부족/)
    assert.doesNotMatch(purchaseRow, /운영 제안 1/)
    assert.equal((html.match(/href="\/inventory\?status=SHORTAGE"/g) ?? []).length, 1)
    assert.doesNotMatch(html, /aria-label="입고 확인"/)
  } finally { cache.clear() }
})

test('이전 분석의 진행 상태와 관계없이 저장된 쿠폰·메뉴·발주 제안만 표시한다', () => {
  const cache = client()
  try {
    const data = briefing(null, page([
      { suggestionId: 11, suggestionType: 'COUPON', title: '쿠폰 검토' },
      { suggestionId: 12, suggestionType: 'MENU', title: '메뉴 검토' },
      { suggestionId: 13, suggestionType: 'PURCHASE', title: '발주 검토' },
    ]))
    data.aiAnalysis.data.runningJob = { jobId: 9, status: 'RUNNING' }
    cache.setQueryData(homeShortagesQueryOptions({}, scope).queryKey, page([]))
    seedSuggestions(cache, data.suggestions.data.content)
    const html = render(cache, data)
    for (const title of ['쿠폰 검토', '메뉴 검토', '발주 검토']) assert.ok(html.includes(title))
    assert.match(html, /href="\/promotions\/11"/)
    assert.match(html, /href="\/menu\/recommendations\?suggestionId=12"/)
    assert.doesNotMatch(html, /아직 등록된 운영 제안이 없습니다|재고 확인 대상/)
  } finally { cache.clear() }
})

test('브리핑 상위 5건이 재고 알림뿐이어도 유형 필터 API로 다른 실제 제안을 읽는다', async () => {
  const cache = client()
  let requested
  const api = createHomeApi(async (path) => {
    requested = new URL(path, 'http://localhost')
    return page([{ suggestionId: 31, suggestionType: 'MENU', title: '신메뉴 검토' }])
  })
  try {
    await cache.fetchQuery(homeSuggestionTypeQueryOptions(api, scope, 'MENU'))
    assert.deepEqual(requested.searchParams.getAll('type'), ['MENU'])
    const data = briefing(null, page(Array.from({ length: 5 }, (_, i) => ({ suggestionId: i, suggestionType: 'STOCK_ALERT', title: '재고 기록 알림' }))))
    assert.match(render(cache, data), /신메뉴 검토/)
    assert.doesNotMatch(render(cache, data), /재고 기록 알림/)
  } finally { cache.clear() }
})

test('조회 실패는 빈 성공이나 이전 부족 요약으로 표시하지 않는다', async () => {
  const cache = client()
  let fail = false
  const options = homeShortagesQueryOptions(createInventoryApi(async () => {
    if (fail) throw new Error('재고 서버 조회 실패')
    return page([{ name: '당근' }])
  }), scope)
  try {
    await cache.fetchQuery(options)
    fail = true
    await assert.rejects(cache.fetchQuery({ ...options, staleTime: 0 }), /재고 서버 조회 실패/)
    const data = briefing(null)
    data.aiAnalysis = { available: false, error: { message: '운영 분석 조회 실패' } }
    const html = render(cache, data)
    assert.doesNotMatch(html, /운영 분석 조회 실패|AI 운영 분석|분석 시작/)
    assert.match(html, /재고 서버 조회 실패/)
    assert.match(html, /부족 재고 확인 필요/)
    assert.doesNotMatch(html, /당근 부족|아직 등록된 운영 제안이 없습니다|확인 대상이 없어요/)
    fail = false
    await cache.fetchQuery({ ...options, staleTime: 0 })
    assert.match(render(cache, briefing()), /당근 부족/)
  } finally { cache.clear() }
})

test('전체보기는 저장된 제안만 조회하고 운영 분석·브리핑·작업 쿼리를 만들지 않는다', async () => {
  const cache = client()
  const api = createHomeApi(async () => page([{ suggestionId: 31, suggestionType: 'MENU', title: '신메뉴 검토' }]))
  try {
    await cache.fetchQuery(homeSuggestionsQueryOptions(api, scope, 0))
    const html = renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(MemoryRouter, null, createElement(Suggestions))))
    assert.match(html, /신메뉴 검토/)
    assert.doesNotMatch(html, /AI 운영 분석|분석 시작|다시 분석|분석을 끝내지/)
    assert.ok(cache.getQueryCache().getAll().every((q) => q.queryKey[1] === 'suggestions'))
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('다른 매장·로그인 세션은 이전 부족 품목과 조회 캐시를 사용하지 않는다', async () => {
  const cache = client()
  const api = createInventoryApi(async () => page([{ name: '이전 매장 재료' }]))
  try {
    const options = homeShortagesQueryOptions(api, scope)
    await cache.fetchQuery(options)
    for (const changed of [{ ...scope, storeId: 994 }, { ...scope, sessionEpoch: 3 }, { ...scope, memberId: 997 }]) assert.notDeepEqual(homeShortagesQueryOptions(api, changed).queryKey, options.queryKey)
    storeInitial.storeId = 994
    assert.doesNotMatch(render(cache, briefing(null)), /이전 매장 재료/)
  } finally { storeInitial.storeId = scope.storeId; cache.clear() }
})
