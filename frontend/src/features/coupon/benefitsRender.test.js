import assert from 'node:assert/strict'
import { after, before, test } from 'node:test'
import { fileURLToPath } from 'node:url'
import { createElement } from 'react'
import { renderToStaticMarkup } from 'react-dom/server'
import { MemoryRouter } from 'react-router-dom'
import { QueryClient, QueryClientProvider } from '@tanstack/react-query'
import { createServer } from 'vite'
import react from '@vitejs/plugin-react'

let server, Hub, HeaderDate, ManualForm, authInitial, storeInitial, previousAuth, previousStore
const scope = { memberId: 996, sessionEpoch: 2, storeId: 995 }
const menuKey = ['menu', scope.memberId, scope.sessionEpoch, scope.storeId, 'list']
const suggestionsKey = ['coupon', 'agent', scope.memberId, scope.sessionEpoch, scope.storeId, 'suggestions', 'open']
before(async () => {
  const root = fileURLToPath(new URL('../../../', import.meta.url))
  server = await createServer({ configFile: false, root, plugins: [react()], resolve: { alias: { '@': `${root}/src` } }, server: { middlewareMode: true, hmr: false, ws: false }, appType: 'custom' })
  ;({ default: Hub } = await server.ssrLoadModule('/src/features/coupon/pages/PromotionHubPage.jsx'))
  ;({ default: HeaderDate } = await server.ssrLoadModule('/src/components/common/HeaderDate.jsx'))
  ;({ ManualCouponForm: ManualForm } = await server.ssrLoadModule('/src/features/coupon/components/ManualCouponCard.jsx'))
  const { useAuthStore } = await server.ssrLoadModule('/src/store/useAuthStore.js')
  const { useStoreSelection } = await server.ssrLoadModule('/src/store/useStoreSelection.js')
  authInitial = useAuthStore.getInitialState(); storeInitial = useStoreSelection.getInitialState()
  previousAuth = { user: authInitial.user, sessionEpoch: authInitial.sessionEpoch }; previousStore = storeInitial.storeId
  Object.assign(authInitial, { user: { memberId: scope.memberId }, sessionEpoch: scope.sessionEpoch }); storeInitial.storeId = scope.storeId
})
after(async () => { Object.assign(authInitial, previousAuth); storeInitial.storeId = previousStore; await server?.close() })

const client = () => new QueryClient({ defaultOptions: { queries: { retry: false, retryOnMount: false } } })
const render = (Component, cache) => renderToStaticMarkup(createElement(QueryClientProvider, { client: cache }, createElement(MemoryRouter, { initialEntries: ['/benefits'] }, createElement(Component))))

test('혜택 만들기는 AI 추천·직접 등록을 함께 제공하고 성과 탭과 오류 재시도는 유지한다', () => {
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
    assert.doesNotMatch(html, /오늘 날씨 \(참고\)|진행 중 · 지난 혜택 성과 보기|목록 새로고침/)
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

test('직접 등록 입력은 현재 판매 기본 메뉴만 보여 주고 실제 발행 대신 미리보기 범위를 안내한다', () => {
  const cache = client()
  try {
    cache.setQueryData(menuKey, [{ id: 1, name: '선택 가능한 라떼', menuType: 'MENU', saleStatus: 'ACTIVE' }, { id: 2, name: '중단된 메뉴', menuType: 'MENU', saleStatus: 'INACTIVE' }, { id: 3, name: '추가 옵션', menuType: 'OPTION', saleStatus: 'ACTIVE' }])
    const html = render(ManualForm, cache)
    assert.match(html, /선택 가능한 라떼/)
    assert.doesNotMatch(html, /중단된 메뉴|추가 옵션|등록 완료/)
    assert.match(html, /입력과 미리보기만 가능/)
    assert.match(html, /창을 닫으면 입력 내용이 사라져요/)
    assert.match(html, /<button(?=[^>]*disabled="")[^>]*>쿠폰 등록 준비 중<\/button>/)
    assert.equal(cache.getMutationCache().getAll().length, 0)
  } finally { cache.clear() }
})

test('메뉴 조회 실패는 입력 내용을 발행하지 않고 오류·재조회 경로를 제공한다', () => {
  const cache = client()
  try {
    cache.getQueryCache().build(cache, { queryKey: menuKey }).setState({ status: 'error', error: new Error('메뉴 조회 실패') })
    const html = render(ManualForm, cache)
    assert.match(html, /메뉴 조회 실패/)
    assert.match(html, /다시 조회/)
    assert.match(html, /<button(?=[^>]*disabled="")[^>]*>입력 내용 미리보기<\/button>/)
  } finally { cache.clear() }
})
