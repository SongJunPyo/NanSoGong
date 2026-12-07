import test from 'node:test'
import assert from 'node:assert/strict'
import { aiJobNotice, aiJobScope, savedJobId } from './useAiJobNoticeStore.js'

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
