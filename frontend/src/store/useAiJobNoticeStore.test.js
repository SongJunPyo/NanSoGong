import test from 'node:test'
import assert from 'node:assert/strict'
import { aiJobFinished, aiJobKey, aiJobNotice, aiJobScope, aiJobSheetOpen, savedJobId, withJob, workingAiJob } from './useAiJobNoticeStore.js'

test('끝난 AI 작업은 종류마다 결과 화면으로 가는 알림이 되고, 같은 작업은 같은 id 다', () => {
  assert.deepEqual(aiJobNotice('MENU', { jobId: 7, status: 'SUCCEEDED', suggestionId: 3 }),
    { id: 'job:7', title: 'AI 신메뉴 추천이 도착했어요', body: '추천 메뉴와 레시피 초안을 확인해 보세요.', link: '/menu/recommendations?suggestionId=3' })
  assert.equal(aiJobNotice('MENU', { jobId: 7, status: 'FAILED' }).link, '/menu/recommendations#ai-menu-recommendations')
  assert.equal(aiJobNotice('COUPON', { jobId: 8, status: 'SUCCEEDED', suggestionId: 5 }).link, '/promotions/5')
  assert.equal(aiJobNotice('COUPON', { jobId: 8, status: 'CANCELED' }).title, 'AI 쿠폰 추천을 만들지 못했어요')
  // 매출 진단은 진단한 기간의 팝업을 연다 (이미 금융 화면이어도 주소가 바뀐다)
  assert.equal(aiJobNotice('SALES_DIAGNOSIS', { jobId: 9, status: 'SUCCEEDED' }, { from: '2026-12-01', to: '2026-12-07', compareFrom: '2026-11-24', compareTo: '2026-11-30' }).link,
    '/finance?aiSheet=diagnosis&from=2026-12-01&to=2026-12-07&compareFrom=2026-11-24&compareTo=2026-11-30#ai-sales-analysis')
  assert.equal(aiJobNotice('SALES_DIAGNOSIS', { jobId: 9, status: 'SUCCEEDED' }).link, '/finance?aiSheet=diagnosis#ai-sales-analysis')
  assert.equal(aiJobNotice('SALES_ACTIONS', { jobId: 10, status: 'FAILED' }).link, '/finance?aiSheet=diagnosis#ai-sales-analysis')
  assert.equal(aiJobNotice('SALES_ACTIONS', { jobId: 10, status: 'SUCCEEDED' }).link, '/finance?aiSheet=actions#ai-sales-analysis')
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
  // 상품 조회가 멈춘 실패는 "찾지 못했어요"가 아니라 원인을 알린다. 로그인 필요면 쇼핑몰 연결 화면으로
  const auth = aiJobNotice('PURCHASE', { jobId: 23, status: 'FAILED', errorCode: 'MALL_AUTH_REQUIRED' })
  assert.deepEqual([auth.title, auth.link], ['쇼핑몰 로그인이 풀려서 멈췄어요', '/settings/integrations/malls'])
  const lookup = aiJobNotice('PURCHASE', { jobId: 24, status: 'FAILED', errorCode: 'LOOKUP_FAILED' })
  assert.deepEqual([lookup.title, lookup.link], ['쇼핑몰 상품을 불러오지 못해 멈췄어요', '/inventory'])
  assert.equal(aiJobNotice('PURCHASE', { jobId: 25, status: 'FAILED', errorCode: 'GENERATION_FAILED' }).title, 'AI가 살 곳을 찾지 못했어요')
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

test('레시피 초안은 기록에 남긴 메뉴 번호로 수정 화면에 가고, 성공이면 그 작업의 초안을 채우게 한다 (#585)', () => {
  const entry = { kind: 'RECIPE_DRAFT', jobId: 31, menuId: 12 }
  assert.deepEqual(aiJobNotice('RECIPE_DRAFT', { jobId: 31, status: 'SUCCEEDED', suggestionId: 50 }, entry),
    { id: 'job:31', title: 'AI 레시피 초안이 도착했어요', body: '메뉴 수정 화면에서 초안을 확인하고 저장해 주세요.', link: '/menu/12/edit?draftJob=31' })
  const failed = aiJobNotice('RECIPE_DRAFT', { jobId: 31, status: 'FAILED', errorCode: 'TIMED_OUT' }, entry)
  assert.equal(failed.title, 'AI 레시피 초안을 만들지 못했어요')
  assert.equal(failed.link, '/menu/12/edit')                                                                 // 실패면 초안 없이 다시 받으러
  assert.equal(aiJobNotice('RECIPE_DRAFT', { jobId: 32, status: 'SUCCEEDED' }, entry).link, '/menu/12/edit')   // 제안 번호가 없으면 실패
  assert.equal(aiJobNotice('RECIPE_DRAFT', { jobId: 33, status: 'SUCCEEDED', suggestionId: 51 }).link, '/menu') // 메뉴 번호를 모르면 메뉴 화면
})

test('메뉴 개선 추천은 메뉴 분석의 AI 메뉴 개선으로 간다 (#585)', () => {
  assert.deepEqual(aiJobNotice('MENU_IMPROVE', { jobId: 41, status: 'SUCCEEDED', suggestionId: 60 }, { kind: 'MENU_IMPROVE', jobId: 41, menuId: 5 }),
    { id: 'job:41', title: 'AI 메뉴 개선 추천이 도착했어요', body: '메뉴 분석의 AI 메뉴 개선에서 확인해 보세요.', link: '/menu/analysis#menu-improve' })
  assert.equal(aiJobNotice('MENU_IMPROVE', { jobId: 42, status: 'FAILED' }).title, 'AI 메뉴 개선 추천을 만들지 못했어요')
})

test('레시피 초안 · 메뉴 개선은 메뉴마다 여러 개를 두고, 링크용 값은 같이 남기되 종류 · 번호를 덮지 않는다 (#585)', () => {
  let list = withJob([], 'RECIPE_DRAFT', 31, 1000, { menuId: 12 })
  list = withJob(list, 'RECIPE_DRAFT', 32, 1100, { menuId: 13 })
  list = withJob(list, 'MENU_IMPROVE', 31, 1200, { menuId: 12 })                          // 다른 종류라 같은 번호여도 따로
  assert.deepEqual(list, [
    { kind: 'RECIPE_DRAFT', jobId: 31, startedAt: 1000, menuId: 12 },
    { kind: 'RECIPE_DRAFT', jobId: 32, startedAt: 1100, menuId: 13 },
    { kind: 'MENU_IMPROVE', jobId: 31, startedAt: 1200, menuId: 12 },
  ])
  assert.deepEqual(withJob([], 'RECIPE_DRAFT', 31, 1000, { kind: 'MENU', jobId: 9, menuId: 12 }),
    [{ kind: 'RECIPE_DRAFT', jobId: 31, startedAt: 1000, menuId: 12 }])
  assert.equal(aiJobSheetOpen({ 'RECIPE_DRAFT:31': true }, 'RECIPE_DRAFT', 31), true)        // 그 초안을 기다리는 화면만 알림을 막는다
  assert.equal(aiJobSheetOpen({ 'RECIPE_DRAFT:31': true }, 'RECIPE_DRAFT', 32), false)
  assert.equal(aiJobSheetOpen({ MENU_IMPROVE: true }, 'MENU_IMPROVE', 41), true)              // 개선 팝업이 열려 있으면 모두 막는다
})

test('진행 중 안내는 신메뉴 · 쿠폰 추천과 매출 진단 · 운영 제안 · 발주 추천 · 주문서 · 레시피 초안 · 메뉴 개선의 가장 최근 작업을, 결과 팝업이 닫혀 있을 때만 고른다', () => {
  const scope = aiJobScope(1, 2)
  const jobs = { [scope]: [{ kind: 'MENU', jobId: 1 }, { kind: 'COUPON', jobId: 2 }, { kind: 'MENU_IMPROVE', jobId: 9 }] }
  assert.deepEqual(workingAiJob({ jobs, openSheets: {} }, scope), { kind: 'MENU_IMPROVE', jobId: 9 })
  assert.deepEqual(workingAiJob({ jobs, openSheets: { MENU_IMPROVE: true } }, scope), { kind: 'COUPON', jobId: 2 })
  const purchases = { [scope]: [{ kind: 'PURCHASE', jobId: 5 }, { kind: 'PURCHASE', jobId: 6 }] }
  assert.deepEqual(workingAiJob({ jobs: purchases, openSheets: {} }, scope), { kind: 'PURCHASE', jobId: 6 })
  assert.deepEqual(workingAiJob({ jobs: purchases, openSheets: { 'PURCHASE:6': true } }, scope), { kind: 'PURCHASE', jobId: 5 })
  assert.deepEqual(workingAiJob({ jobs: { [scope]: [{ kind: 'SALES_ACTIONS', jobId: 4 }] }, openSheets: {} }, scope), { kind: 'SALES_ACTIONS', jobId: 4 })
  assert.deepEqual(workingAiJob({ jobs, openSheets: { MENU_IMPROVE: true, COUPON: true } }, scope), { kind: 'MENU', jobId: 1 })
  assert.equal(workingAiJob({ jobs: { [scope]: [{ kind: 'SALES_DIAGNOSIS', jobId: 3 }] }, openSheets: { SALES: true } }, scope), null)
  assert.deepEqual(workingAiJob({ jobs: { [scope]: [{ kind: 'SALES_DIAGNOSIS', jobId: 3 }] }, openSheets: {} }, scope), { kind: 'SALES_DIAGNOSIS', jobId: 3 })
  const drafts = { [scope]: [{ kind: 'CHECKOUT', jobId: 7 }, { kind: 'RECIPE_DRAFT', jobId: 8, menuId: 3 }] }
  assert.equal(workingAiJob({ jobs: drafts, openSheets: {} }, scope).kind, 'RECIPE_DRAFT')
  assert.deepEqual(workingAiJob({ jobs: drafts, openSheets: { 'RECIPE_DRAFT:8': true } }, scope), { kind: 'CHECKOUT', jobId: 7 })
  assert.equal(workingAiJob({ jobs: drafts, openSheets: { 'RECIPE_DRAFT:8': true, 'CHECKOUT:7': true } }, scope), null)
  assert.equal(workingAiJob({ jobs: {}, openSheets: {} }, scope), null)
})

test('조회가 실패해 확인을 멈춘 작업은 진행 중 안내에서 뺀다', () => {
  const scope = aiJobScope(1, 2)
  const jobs = { [scope]: [{ kind: 'MENU', jobId: 1 }, { kind: 'PURCHASE', jobId: 6 }] }
  assert.deepEqual(workingAiJob({ jobs, openSheets: {}, unreachable: { [aiJobKey(scope, 'PURCHASE', 6)]: true } }, scope), { kind: 'MENU', jobId: 1 })
  const both = { [aiJobKey(scope, 'PURCHASE', 6)]: true, [aiJobKey(scope, 'MENU', 1)]: true }
  assert.equal(workingAiJob({ jobs, openSheets: {}, unreachable: both }, scope), null)
  assert.deepEqual(workingAiJob({ jobs, openSheets: {}, unreachable: { [aiJobKey(aiJobScope(1, 3), 'PURCHASE', 6)]: true } }, scope), { kind: 'PURCHASE', jobId: 6 })   // 다른 매장의 실패는 상관없다
})
