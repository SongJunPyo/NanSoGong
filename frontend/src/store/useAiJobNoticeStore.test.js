import test from 'node:test'
import assert from 'node:assert/strict'
import { aiJobFinished, aiJobNotice, aiJobScope, aiJobSheetOpen, savedJobId, withJob } from './useAiJobNoticeStore.js'

test('끝난 AI 작업은 종류마다 결과 화면으로 가는 알림이 되고, 같은 작업은 같은 id 다', () => {
  assert.deepEqual(aiJobNotice('MENU', { jobId: 7, status: 'SUCCEEDED', suggestionId: 3 }),
    { id: 'job:7', title: 'AI 신메뉴 추천이 도착했어요', body: '추천 메뉴와 레시피 초안을 확인해 보세요.', link: '/menu/recommendations?suggestionId=3' })
  assert.equal(aiJobNotice('MENU', { jobId: 7, status: 'FAILED' }).link, '/menu/recommendations#ai-menu-recommendations')
  assert.equal(aiJobNotice('COUPON', { jobId: 8, status: 'SUCCEEDED', suggestionId: 5 }).link, '/promotions/5')
  assert.equal(aiJobNotice('COUPON', { jobId: 8, status: 'CANCELED' }).title, 'AI 쿠폰 추천을 만들지 못했어요')
  assert.equal(aiJobNotice('SALES_DIAGNOSIS', { jobId: 9, status: 'SUCCEEDED' }).link, '/finance#ai-sales-analysis')
  assert.equal(aiJobNotice('SALES_ACTIONS', { jobId: 10, status: 'SUCCEEDED' }).title, 'AI 운영 제안이 도착했어요')
  assert.equal(aiJobNotice('UNKNOWN', { jobId: 1, status: 'SUCCEEDED' }), null)
})

test('작업 번호는 회원 · 매장별로 종류마다 찾는다', () => {
  assert.equal(aiJobScope(null, 2), null)
  const state = { jobs: { '1:2': [{ kind: 'MENU', jobId: 4 }, { kind: 'COUPON', jobId: 5 }] } }
  assert.equal(savedJobId(state, '1:2', 'COUPON'), 5)
  assert.equal(savedJobId(state, '1:3', 'COUPON'), null)
  assert.equal(savedJobId(state, '1:2', 'SALES_DIAGNOSIS'), null)
})

test('발주 추천은 제안 번호가 있어야 도착 알림이고, 없으면 재고 화면으로 가는 실패 알림이다', () => {
  assert.deepEqual(aiJobNotice('PURCHASE', { jobId: 21, status: 'SUCCEEDED', suggestionId: 40 }),
    { id: 'job:21', title: 'AI 발주 제안이 도착했어요', body: '살 곳과 수량을 확인하고 승인해 주세요.', link: '/orders/recommendation/40' })
  const noSuggestion = aiJobNotice('PURCHASE', { jobId: 22, status: 'SUCCEEDED' })
  assert.equal(noSuggestion.title, 'AI가 살 곳을 찾지 못했어요')
  assert.equal(noSuggestion.link, '/inventory')
  assert.equal(aiJobFinished('PURCHASE', { status: 'RUNNING' }), false)
  assert.equal(aiJobFinished('PURCHASE', { status: 'FAILED' }), true)
})

test('주문서 만들기는 발주 상세의 주문서 상태로 끝남 · 성공을 본다', () => {
  const creating = { id: 7, checkout: { state: 'CREATING', checkoutId: null } }
  const ready = { id: 7, checkout: { state: 'AWAITING_PAYMENT', checkoutId: 'CK-1' } }
  const failed = { id: 7, checkout: { state: 'FAILED', checkoutId: null, message: '품절' } }
  assert.equal(aiJobFinished('CHECKOUT', creating), false)
  assert.equal(aiJobFinished('CHECKOUT', ready), true)
  assert.equal(aiJobFinished('CHECKOUT', undefined), false)
  assert.deepEqual(aiJobNotice('CHECKOUT', ready),
    { id: 'checkout:7:CK-1', title: '주문서가 준비됐어요', body: '쇼핑몰 화면에서 금액을 확인하고 결제해 주세요.', link: '/orders/checkout?order=7' })
  assert.equal(aiJobNotice('CHECKOUT', failed).link, '/orders/queue')
  assert.equal(aiJobNotice('CHECKOUT', { id: 7, checkout: null }).title, '주문서를 만들지 못했어요')
})

test('발주 추천 · 주문서는 여러 개를 두고, 다른 종류는 종류마다 하나만 둔다', () => {
  let list = withJob([], 'PURCHASE', 1)
  list = withJob(list, 'PURCHASE', 2)
  list = withJob(list, 'CHECKOUT', 1)
  list = withJob(list, 'PURCHASE', 2)
  assert.deepEqual(list, [{ kind: 'PURCHASE', jobId: 1 }, { kind: 'CHECKOUT', jobId: 1 }, { kind: 'PURCHASE', jobId: 2 }])
  assert.deepEqual(withJob(withJob([], 'MENU', 3), 'MENU', 4), [{ kind: 'MENU', jobId: 4 }])
})

test('결과 화면이 열려 있으면 종류 전체 또는 그 작업 하나만 알림을 막는다', () => {
  assert.equal(aiJobSheetOpen({ MENU: true }, 'MENU', 9), true)
  assert.equal(aiJobSheetOpen({ 'PURCHASE:5': true }, 'PURCHASE', 5), true)
  assert.equal(aiJobSheetOpen({ 'PURCHASE:5': true }, 'PURCHASE', 6), false)
  assert.equal(aiJobSheetOpen({ 'PURCHASE:5': false }, 'PURCHASE', 5), false)
  assert.equal(aiJobSheetOpen({}, 'UNKNOWN', 1), false)
})

test('같은 발주를 다시 만들다 실패해도 시작 시각이 달라 알림 id 가 겹치지 않는다', () => {
  const failed = { id: 7, checkout: { state: 'FAILED', checkoutId: null } }
  const first = aiJobNotice('CHECKOUT', failed, { kind: 'CHECKOUT', jobId: 7, startedAt: 1000 })
  const second = aiJobNotice('CHECKOUT', failed, { kind: 'CHECKOUT', jobId: 7, startedAt: 2000 })
  assert.equal(first.id, 'checkout:7:1000:FAILED')
  assert.notEqual(first.id, second.id)
  assert.deepEqual(withJob([], 'CHECKOUT', 7, 1000), [{ kind: 'CHECKOUT', jobId: 7, startedAt: 1000 }])
  assert.deepEqual(withJob(withJob([], 'CHECKOUT', 7, 1000), 'CHECKOUT', 7, 2000), [{ kind: 'CHECKOUT', jobId: 7, startedAt: 2000 }])
})
