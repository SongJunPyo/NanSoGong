import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'
import { initialCouponDraft, createCouponPreview, couponPreviewKey, couponExpiry } from './couponComposerModel.js'
import { promotionsQueryOptions, promotionPerformanceQueryOptions } from './coupon-read-queries.js'
import { todayDateKey } from '../../utils/format.js'

let server, Hub, HeaderDate, WeatherAnalysis, Composer, ContentFields, Management, ComparisonChart, SuggestCard, CreatePage, ManagementActions, RecommendationResult, couponApi, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 996, sessionEpoch: 2, storeId: 995 }
const menuKey = ['menu', scope.memberId, scope.sessionEpoch, scope.storeId, 'list']
const suggestionsKey = ['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId, 'suggestions', 'open']
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Hub } = await server.ssrLoadModule('/src/features/coupon/pages/PromotionHubPage.jsx'))
  ;({ default: HeaderDate } = await server.ssrLoadModule('/src/components/common/HeaderDate.jsx'))
  ;({ default: WeatherAnalysis } = await server.ssrLoadModule('/src/features/weather/components/WeatherAnalysis.jsx'))
  ;({ CouponComposer: Composer } = await server.ssrLoadModule('/src/features/coupon/pages/CouponCreatePage.jsx'))
  ;({ default: ContentFields } = await server.ssrLoadModule('/src/features/coupon/components/CouponContentFields.jsx'))
  ;({ default: Management } = await server.ssrLoadModule('/src/features/coupon/pages/PromotionPerformancePage.jsx'))
  ;({ CouponComparisonChart: ComparisonChart } = await server.ssrLoadModule('/src/features/coupon/components/CouponPerformancePanel.jsx'))
  ;({ SuggestCard } = await server.ssrLoadModule('/src/features/coupon/pages/PromotionHubPage.jsx'))
  ;({ default: CreatePage } = await server.ssrLoadModule('/src/features/coupon/pages/CouponCreatePage.jsx'))
  ;({ default: ManagementActions } = await server.ssrLoadModule('/src/features/coupon/components/CouponManagementActions.jsx'))
  ;({ default: RecommendationResult } = await server.ssrLoadModule('/src/features/coupon/components/CouponRecommendationResult.jsx'))
  ;({ couponApi } = await server.ssrLoadModule('/src/api/coupon.js'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

const client = () => new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } })
const render = (Component, cache, path = '/benefits') => renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(MemoryRouter, { initialEntries: [path] }, createElement(Component))))

test('쿠폰 생성은 AI·직접 등록 카드와 관리 탭을 제공하고 운영 설정 카드는 제거한다', () => {
  const cache = client()
  try {
    cache.getQueryCache().build(cache, { queryKey: suggestionsKey }).setState({ status: 'error', error: new Error('추천 목록 조회 실패') })
    const html = render(Hub, cache)
    assert.match(html, /id="ai-benefit-recommendations"/)
    assert.match(html, /사장님 직접 등록 쿠폰/)
    assert.match(html, /쿠폰 직접 등록/)
    assert.match(html, /추천 목록 조회 실패/)
    assert.match(html, /다시 불러오기/)
    assert.match(html, /href="\/benefits\/performance"/)
    assert.doesNotMatch(html, /오늘 날씨 \(참고\)|쿠폰 운영 설정|목록 새로고침/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('헤더 날씨는 실제 예보와 상세 열기 접근성·툴팁을 제공하고 오류·로딩에도 진입을 유지한다', () => {
  const props = { onWeatherOpen: () => {}, weather: { mock: false, forecast: { sky: 'CLEAR', precipitationType: 'NONE', temperatureC: 11, precipitationProbability: 10 } } }
  const html = renderToStaticMarkup(createElement(HeaderDate, props))
  assert.match(html, /aria-label="AI 날씨 분석, 날씨 예보 맑음 11° · 강수확률 10%"/)
  assert.match(html, /aria-haspopup="dialog" aria-expanded="false"/)
  assert.match(html, />AI 날씨 분석<\/span>/)
  const failed = renderToStaticMarkup(createElement(HeaderDate, { ...props, weather: null, error: '예보 조회 실패' }))
  assert.match(failed, /aria-label="AI 날씨 분석, 날씨 확인 필요"/)
  assert.doesNotMatch(failed, /11°/)
  assert.match(renderToStaticMarkup(createElement(HeaderDate, { ...props, weather: null, pending: true })), /AI 날씨 분석, 날씨 조회 중/)
})

test('직접 등록은 입력과 실시간 미리보기를 제공하고 실제 발행 mutation을 만들지 않는다', () => {
  const cache = client()
  try {
    cache.setQueryData(menuKey, [])
    const html = render(Composer, cache)
    for (const text of ['쿠폰 제목', '쿠폰 내용', '쿠폰 종류', '할인 금액', '최소 주문 금액', '쿠폰 적용 범위', '쿠폰 유효기간', '쿠폰 미리보기', '화면 시연', '실제 고객 발송과 POS 등록은 하지 않아요']) assert.ok(html.includes(text), text)
    assert.match(html, /STEP 1/)
    assert.match(html, /총 주문 금액 10% 할인/)
    assert.match(html, />다음</)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('특정 상품 조회 실패는 오류·재조회 경로를 보이며 상품을 임의로 채우지 않는다', () => {
  const html = renderToStaticMarkup(createElement(ContentFields, { draft: { ...initialCouponDraft(), scope: 'MENU' }, change: () => {}, errors: {}, menus: { isError: true, error: new Error('메뉴 조회 실패'), refetch: () => {} }, options: [] }))
  assert.match(html, /메뉴 조회 실패/)
  assert.match(html, /다시 조회/)
})

test('공통 헤더는 긴 매장명·제목과 시연 날씨·알림·설정을 함께 렌더링한다', () => {
  const cache = client()
  try {
    const name = '모닝컵아주긴이름의카페서울역앞매장'
    cache.setQueryData(['auth', 'stores', scope.memberId], [{ storeId: scope.storeId, name }])
    cache.setQueryData(['weather', 'store', scope.storeId, scope.memberId, scope.sessionEpoch], { mock: true, forecast: { sky: 'CLEAR', precipitationType: 'NONE', temperatureC: 11 } })
    const html = render(Hub, cache)
    assert.ok(html.includes(name))
    const heading = html.match(/<h1[^>]*>.*?<\/h1>/)?.[0]
    assert.match(heading, />쿠폰<\/span>/)
    assert.doesNotMatch(heading.split('>')[0], /truncate/)
    assert.match(html, /시연 날씨 맑음 11°/)
    assert.match(html, /알림, 읽지 않은 알림/)
    assert.match(html, /aria-label="설정"/)
  } finally { cache.clear() }
})

test('날씨 수요 타이머 진행은 실제 AI 분석으로 표시하지 않고 시연임을 안내한다', () => {
  const cache = client()
  try {
    const html = render(WeatherAnalysis, cache)
    assert.match(html, /날씨별 수요·운영 제안은 시연 예시예요/)
    assert.match(html, /실제 AI 분석 결과가 아니에요/)
    assert.doesNotMatch(html, /AI가 수요를 분석하고 있어요|분석을 마쳤어요/)
  } finally { cache.clear() }
})


test('AI 쿠폰 추천은 작업 중에도 같은 버튼명과 진행 팝업 진입을 유지한다', () => {
  const html = renderToStaticMarkup(createElement(SuggestCard, { suggest: { running: true, job: { status: 'RUNNING', currentStep: 'generate_condition' }, start: () => {} } }))
  assert.match(html, />AI 쿠폰 추천<\/button>/)
  assert.match(html, /aria-haspopup="dialog" aria-expanded="false"/)
  assert.doesNotMatch(html, /추천 진행 보기|disabled=""|추천이 도착했어요/)
})

test('AI 쿠폰 추천 완료 후 API 결과를 같은 화면에 표시하고 바로 보기 없이 결과 팝업을 다시 연다', async () => {
  const cache = client()
  const previousFetch = globalThis.fetch
  const requests = []
  const suggestion = { suggestionId: 51, suggestionType: 'COUPON', status: 'PENDING', title: '점심 쿠폰', version: 1, payload: { name: '점심 할인', discountType: 'AMOUNT', discountValue: 1000, menuIds: [1], reason: '점심 시간 주문이 줄었어요.', validFrom: '2026-12-05', validTo: '2026-12-31' } }
  globalThis.fetch = async (url) => { requests.push(url); return Response.json(suggestion) }
  try {
    cache.setQueryData(menuKey, [{ id: 1, name: '아메리카노', menuType: 'MENU', saleStatus: 'ACTIVE' }])
    const Result = () => createElement(RecommendationResult, { id: 51, onSuggestionChange: () => {}, onClose: () => {} })
    assert.match(render(Result, cache), /추천을 불러오고 있어요/)
    const queryKey = ['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId, 'suggestion', '51']
    await cache.fetchQuery({ queryKey, queryFn: ({ signal }) => couponApi.getSuggestion(scope.storeId, 51, { signal }), retry: false })
    const html = render(Result, cache)
    assert.equal(requests.length, 1)
    assert.ok(requests[0].endsWith(`/stores/${scope.storeId}/agent/suggestions/51`))
    for (const text of ['점심 할인', '점심 시간 주문이 줄었어요.', '쿠폰 정보', '검증한 손익', '바꿔서 다시 추천받기', '발행 여부 결정', '조건 수정']) assert.ok(html.includes(text), text)
    assert.match(html, />닫기<\/button>/)
    assert.doesNotMatch(html, /바로 보기|쿠폰 목록으로|쿠폰 생성<\/span>/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
    const Completed = () => createElement(SuggestCard, { suggest: { running: false, job: { status: 'SUCCEEDED' }, suggestionId: 51, start: () => assert.fail('완료된 작업을 다시 시작하면 안 된다') } })
    const completed = render(Completed, cache)
    assert.match(completed, />AI 쿠폰 추천<\/button>/)
    assert.match(completed, /aria-haspopup="dialog"/)
    assert.doesNotMatch(completed, /바로 보기|href="\/promotions\/51"/)
  } finally { globalThis.fetch = previousFetch; cache.clear() }
})

test('등록 시연 기록을 쿠폰 관리 목록에서 읽고 실제 사용 성과와 분리한다', () => {
  const cache = client()
  try {
    const today = todayDateKey()
    const range = { from: `${today.slice(0, 7)}-01`, to: couponExpiry(today, 31), status: '', page: 0 }
    const record = createCouponPreview({ id: 'preview-flow', draft: { ...initialCouponDraft(), title: '직접 만든 쿠폰' }, send: { audience: 'ALL', schedule: 'NOW' }, menuNames: [], storeName: '모닝컵' })
    cache.setQueryData(couponPreviewKey(scope), [record])
    cache.setQueryData(promotionsQueryOptions({}, scope, range).queryKey, { coupons: { content: [], totalPages: 0, totalElements: 0, last: true }, collections: [] })
    const html = render(Management, cache, '/benefits/performance')
    for (const text of ['쿠폰 리스트', '직접 만든 쿠폰', '진행 중', '기간 종료', '운영 예정', '쿠폰 성과', '화면 시연 쿠폰에는 실제 사용 실적이 없어요']) assert.ok(html.includes(text), text)
    assert.doesNotMatch(html, /혜택 만들기|혜택 성과|쿠폰 운영 설정/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
    assert.ok(!cache.getQueryCache().getAll().some((query) => query.queryKey.includes('performance')))
  } finally { cache.clear() }
})

test('실제 쿠폰 성과는 서버 집계로 표시하고 미수신을 가짜 실적으로 채우지 않는다', () => {
  const cache = client()
  try {
    const today = todayDateKey()
    const range = { from: `${today.slice(0, 7)}-01`, to: couponExpiry(today, 31), status: '', page: 0 }
    const item = { coupon: { couponId: 32, name: '라떼 할인', validFrom: today, validTo: today, posSyncStatus: 'SYNCED' }, periodStatus: 'RUNNING', conditionsReadable: true, conditions: { discountType: 'AMOUNT', discountValue: 500 }, usage: { useCount: 20, discountAmount: 10000, appliedSales: 80000 } }
    cache.setQueryData(promotionsQueryOptions({}, scope, range).queryKey, { coupons: { content: [item], totalPages: 1, totalElements: 1, last: true } })
    cache.setQueryData(promotionPerformanceQueryOptions({}, scope, 32, range).queryKey, { item, comparison: { comparable: false, limitations: ['SALES_NOT_FULLY_RECEIVED'] }, collection: { status: 'UNAVAILABLE', missingReasons: ['COLLECTION_STATUS_UNAVAILABLE'] } })
    const html = render(Management, cache, '/benefits/performance')
    for (const text of ['20건', '10,000원', '80,000원', '전후 비교할 자료가 아직 부족해요', '사용 기록 수신 상태를 확인하지 못했어요']) assert.ok(html.includes(text), text)
    assert.doesNotMatch(html, /화면 시연 쿠폰에는/)
  } finally { cache.clear() }
})

test('성과 비교 그래프는 받은 수치를 그대로 라벨로 표시한다', () => {
  const comparison = { comparable: true, before: { from: '2026-11-01', to: '2026-11-07', salesAmount: 1000000, orderCount: 100 }, during: { from: '2026-11-08', to: '2026-11-14', salesAmount: 1200000, orderCount: 120 }, salesChange: { amount: 200000, rate: 20 }, orderChange: { amount: 20, rate: 20 } }
  const html = renderToStaticMarkup(createElement(ComparisonChart, { comparison }))
  for (const text of ['매출 변화', '주문 변화', '1,000,000원', '1,200,000원', '+200,000원', '+20건']) assert.ok(html.includes(text), text)
})


test('추천 카드는 근거와 생성 링크를 제공하고 긴 상세·발행 결정 버튼을 나열하지 않는다', () => {
  const cache = client()
  try {
    cache.setQueryData(suggestionsKey, { content: [{ suggestionId: 51, suggestionType: 'COUPON', status: 'PENDING', title: '점심 쿠폰', payload: { name: '점심 할인', discountType: 'AMOUNT', discountValue: 1000, reason: '점심 시간 주문이 줄었어요.', validFrom: '2026-12-05', validTo: '2026-12-31' } }] })
    const html = render(Hub, cache)
    for (const text of ['점심 할인', '1,000원 할인', '점심 시간 주문이 줄었어요.']) assert.ok(html.includes(text), text)
    assert.ok(html.includes('href="/benefits/create?suggestionId=51"'))
    assert.doesNotMatch(html, /발행 여부 결정|조건 수정|쿠폰 목록으로|최대 할인 부담|매장에 맞는 쿠폰으로/)
  } finally { cache.clear() }
})

test('AI 추천은 생성 화면에서 서버 검증 조건을 읽고 최종 승인 단계와 분리한다', () => {
  const cache = client()
  try {
    const suggestion = { suggestionId: 51, suggestionType: 'COUPON', status: 'PENDING', title: '점심 쿠폰', version: 1, payload: { name: '점심 할인', goal: 'SLOW_HOURS', discountType: 'AMOUNT', discountValue: 1000, reason: '점심 주문 감소', menuIds: [1], issueQty: 20, validFrom: '2026-12-05', validTo: '2026-12-31' } }
    cache.setQueryData(['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId, 'suggestion', '51'], suggestion)
    cache.setQueryData(menuKey, [{ id: 1, name: '아메리카노', menuType: 'MENU', saleStatus: 'ACTIVE' }])
    const html = render(CreatePage, cache, '/benefits/create?suggestionId=51')
    for (const text of ['STEP 1. 쿠폰 만들기', '추천 조건을 확인해 주세요', '아메리카노', '다음']) assert.ok(html.includes(text), text)
    assert.doesNotMatch(html, /발송을 완료했습니다|발행 여부 결정|이 조건으로 다시 검증하고 저장/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
    const confirmation = render(CreatePage, cache, '/benefits/create?suggestionId=51&step=confirm')
    assert.match(confirmation, /STEP 2. 최종 확인/)
    assert.match(confirmation, /확인 · 쿠폰 생성/)
    assert.match(confirmation, /지금 원가 · 예산 · 진행 중인 쿠폰으로 조건을 다시 검증/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('실제 쿠폰과 시연 쿠폰은 각각 수정 경로를 제공하고 준비 중 문구를 제거한다', () => {
  const cache = client()
  try {
    const Real = () => createElement(ManagementActions, { item: { coupon: { couponId: 88, validTo: '2099-12-31', managementStatus: 'ACTIVE' } } })
    const real = render(Real, cache)
    assert.ok(real.includes('href="/benefits/create?couponId=88"'))
    assert.doesNotMatch(real, /API 연결 준비 중|disabled=""/)
    const record = createCouponPreview({ id: 'editable', draft: initialCouponDraft(), send: { audience: 'ALL', schedule: 'NOW' }, menuNames: [] })
    const Component = () => createElement(ManagementActions, { record })
    const preview = render(Component, cache)
    assert.ok(preview.includes('href="/benefits/create?previewId=editable"'))
    assert.match(preview, /쿠폰 취소/)
    assert.doesNotMatch(preview, /disabled=""/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('실제 쿠폰 수정 경로는 관리 API 조건을 채우고 시연 발송 대신 최종 확인으로 연결한다', () => {
  const cache = client()
  try {
    cache.setQueryData(['coupon', 'read', scope.memberId, scope.sessionEpoch, scope.storeId, 'management', '88'], {
      coupon: { couponId: 88, name: '실제 쿠폰', revision: 1, managementStatus: 'ACTIVE', validFrom: todayDateKey(), validTo: '2099-12-31', issueQty: 20 },
      conditions: { goal: 'SLOW_HOURS', discountType: 'AMOUNT', discountValue: 700, menuIds: [1], reason: '오후 방문 늘리기' }, history: [],
    })
    cache.setQueryData(['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId, 'settings'], { goal: 'SLOW_HOURS' })
    cache.setQueryData(menuKey, [{ id: 1, name: '카페라떼', menuType: 'MENU', saleStatus: 'ACTIVE' }])
    const html = render(CreatePage, cache, '/benefits/create?couponId=88')
    for (const text of ['쿠폰 조건 수정', '실제 쿠폰', '카페라떼', 'value="700"', '다음 · 수정 내용 확인']) assert.ok(html.includes(text), text)
    assert.doesNotMatch(html, /화면 시연 · 실제 고객 발송|발송을 완료했습니다/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})
