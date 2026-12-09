import test from 'node:test'
import assert from 'node:assert/strict'
import { createApiTransport } from '../../api/auth-transport.js'
import { createCouponApi } from '../../api/coupon-server.js'
import {
  benefitText, budgetAfterText, canDecide, canHold, daysText, isPrecheckHold, issuesOf, jobFailureMessage, jobSteps, limitText, marginText,
  menuText, periodText, timeText,
} from './promotionModel.js'

// contracts/coupon-suggest/suggestion.pending.request.json 의 모양
const payload = {
  name: '평일 오후 라떼 500원', goal: 'SLOW_HOURS', menuIds: [10, 11], discountType: 'AMOUNT', discountValue: '500',
  validFrom: '2026-12-01', validTo: '2026-12-14', timeRanges: [{ start: '14:00', end: '17:00' }],
  daysOfWeek: ['MON', 'TUE', 'WED', 'THU', 'FRI'], issueQty: 30, usageLimitQty: null, reason: '한가한 오후 방문을 늘립니다',
}
const calculated = {
  menus: [{ menuId: 10, marginRate: 66.3 }, { menuId: 11, marginRate: 58.04 }], maxDiscountAmount: 15000, budgetRemainingAfter: 55000,
}

test('쿠폰 조건을 계약 값 그대로 한글로 보여 준다 (빈 요일 · 시간대는 매일 · 하루 종일)', () => {
  assert.equal(benefitText(payload), '500원 할인')
  assert.equal(benefitText({ discountType: 'RATE', discountValue: 10 }), '10% 할인')
  assert.equal(benefitText({}), '확인 불가')
  assert.equal(periodText(payload), '12.1–12.14')
  assert.equal(periodText({ validFrom: '2026-12-05', validTo: '2026-12-05' }), '12.5')
  assert.equal(daysText(payload.daysOfWeek), '평일')
  assert.equal(daysText(['SUN', 'SAT']), '주말')
  assert.equal(daysText([]), '매일')
  assert.equal(daysText(['FRI', 'MON']), '월·금')
  assert.equal(timeText(payload.timeRanges), '14:00–17:00')
  assert.equal(timeText([]), '하루 종일')
  assert.equal(limitText(payload), '30장')
  assert.equal(limitText({ issueQty: 30, usageLimitQty: 20 }), '30장 · 사용 한도 20회')
  assert.equal(menuText([10, 99], { 10: '카페라떼' }), '카페라떼 · 메뉴 #99')
})

test('검증 값: 가장 낮은 마진율, 원가 모르는 메뉴 · 예산 초과 · 월 예산 없음을 구분한다', () => {
  assert.equal(marginText(calculated), '최저 58.0%')
  assert.equal(marginText({ menus: [{ marginRate: 40 }, { marginRate: null }] }), '40.0% (일부 메뉴 원가 모름)')
  assert.equal(marginText({ menus: [{ marginRate: null }] }), '확인 불가')
  assert.equal(marginText(null), '확인 불가')
  assert.equal(budgetAfterText({ issues: [], calculated }), '55,000원 남음')
  assert.equal(budgetAfterText({ issues: [{ code: 'OVER_BUDGET' }], calculated: { budgetRemainingAfter: -20000 } }), '20,000원 초과')
  assert.equal(budgetAfterText({ issues: [], calculated: { budgetRemainingAfter: null } }), '월 예산 없음')
  // 예산은 있지만 기존 쿠폰의 할인 부담을 계산하지 못함 → 월 예산 없음이 아니다 (PR 리뷰)
  assert.equal(budgetAfterText({ issues: [{ code: 'BUDGET_UNKNOWN', message: '예산을 확인할 수 없어요' }], calculated: { budgetRemainingAfter: null } }), '예산 확인 불가')
  assert.equal(budgetAfterText(null), '확인 불가')
})

test('결정: 승인 대기 · 보류만 결정, 보류는 승인 대기에서만. 보완 필요는 승인할 수 없다', () => {
  assert.equal(canDecide({ status: 'PENDING' }), true)
  assert.equal(canDecide({ status: 'ON_HOLD' }), true)
  assert.equal(canDecide({ status: 'NEEDS_FIX' }), false)
  assert.equal(canDecide({ status: 'APPROVED' }), false)
  assert.equal(canHold({ status: 'PENDING' }), true)
  assert.equal(canHold({ status: 'ON_HOLD' }), false)
})

test('보완 필요: 사전 점검은 evidence.issues, 검증 실패는 마지막 검증의 issues', () => {
  const precheck = { status: 'NEEDS_FIX', payload: {}, evidence: { stage: 'PRECHECK', issues: [{ code: 'NO_COUPON_SETTINGS', message: '설정을 저장해 주세요' }] } }
  assert.equal(isPrecheckHold(precheck), true)
  assert.deepEqual(issuesOf(precheck), [{ code: 'NO_COUPON_SETTINGS', message: '설정을 저장해 주세요' }])
  const validation = { status: 'NEEDS_FIX', evidence: { stage: 'VALIDATION', issues: [], validation: { issues: [{ code: 'LOW_MARGIN', menuId: 10, message: '' }] } } }
  assert.equal(isPrecheckHold(validation), false)
  assert.deepEqual(issuesOf(validation), [{ code: 'LOW_MARGIN', message: '조건을 확인해 주세요.' }])
  assert.deepEqual(issuesOf({ evidence: null }), [])
})

test('작업 단계는 서버 currentStep 까지만 완료로, 고치는 중 · 실패를 그대로 보여 준다', () => {
  const statuses = (job) => jobSteps(job).map((step) => step.status)
  assert.deepEqual(statuses({ status: 'PENDING', currentStep: null }), ['pending', 'pending', 'pending', 'pending'])
  assert.deepEqual(statuses({ status: 'RUNNING', currentStep: 'START' }), ['active', 'pending', 'pending', 'pending'])
  assert.deepEqual(statuses({ status: 'RUNNING', currentStep: 'generate_condition' }), ['done', 'active', 'pending', 'pending'])
  const revising = jobSteps({ status: 'RUNNING', currentStep: 'revise' })
  assert.equal(revising[2].status, 'active')
  assert.match(revising[2].detail, /고치는 중/)
  assert.deepEqual(statuses({ status: 'FAILED', currentStep: 'validate', errorCode: 'TIMED_OUT' }), ['done', 'done', 'failed', 'pending'])
  assert.deepEqual(statuses({ status: 'SUCCEEDED', currentStep: 'save' }), ['done', 'done', 'done', 'done'])
  assert.match(jobFailureMessage({ status: 'FAILED', errorCode: 'TIMED_OUT' }), /제한 시간/)
  assert.match(jobFailureMessage({ status: 'FAILED', errorCode: 'SOMETHING_NEW' }), /끝내지 못했어요/)
})

test('추천 HTTP: 시작 → 작업 조회 → 결정 전 목록 · 한 건 → 결정 본문 (이유는 다듬어 보내고 빈 값은 null)', async () => {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-only', sessionEpoch: 1 }),
    fetcher: async (url, options) => { calls.push({ url, options }); return { ok: true, status: 200, json: async () => ({}) } } })
  const api = createCouponApi(transport.request)
  await api.startSuggestion(11)
  await api.getAgentJob(11, 5)
  await api.getSuggestions(11, { statuses: ['PENDING', 'NEEDS_FIX', 'ON_HOLD'] })
  await api.getSuggestion(11, 41)
  await api.decide(11, 41, { decision: 'REJECTED', reason: '  다음 주에 바꿀게요 ' })
  await api.decide(11, 41, { decision: 'APPROVED', reason: '   ' })
  await api.getRunningJob(11)
  await api.getRunningJob(11, { suggestionId: 41 })
  assert.deepEqual(calls.map((c) => [c.options.method ?? 'GET', c.url]), [
    ['POST', '/api/stores/11/coupons/suggestion-jobs'],
    ['GET', '/api/stores/11/agent/jobs/5'],
    ['GET', '/api/stores/11/agent/suggestions?type=COUPON&page=0&size=20&status=PENDING&status=NEEDS_FIX&status=ON_HOLD'],
    ['GET', '/api/stores/11/agent/suggestions/41'],
    ['POST', '/api/stores/11/coupons/suggestions/41/decisions'],
    ['POST', '/api/stores/11/coupons/suggestions/41/decisions'],
    ['GET', '/api/stores/11/coupons/suggestion-jobs/running-job'],
    ['GET', '/api/stores/11/coupons/suggestion-jobs/running-job?suggestionId=41'],
  ])
  assert.deepEqual(JSON.parse(calls[4].options.body), { decision: 'REJECTED', reason: '다음 주에 바꿀게요' })
  assert.deepEqual(JSON.parse(calls[5].options.body), { decision: 'APPROVED', reason: null })
  assert.throws(() => api.decide(11, 41, { decision: 'MAYBE' }), /결정을 다시/)
  assert.throws(() => api.decide(11, 41, { decision: 'REJECTED', reason: '가'.repeat(501) }), /500자/)
  assert.throws(() => api.getSuggestion(null, 41), /매장/)
  assert.equal(calls.length, 8)
})

test('다시 추천 요청: 쿠폰 추천의 검토 대기 · 보완 필요 · 보류만, 결정 · 대체 · 다른 유형은 아니다', async () => {
  const { canRegenerate } = await import('./promotionModel.js')
  const coupon = (status) => ({ suggestionType: 'COUPON', status })
  assert.equal(canRegenerate(coupon('PENDING')), true)
  assert.equal(canRegenerate(coupon('NEEDS_FIX')), true)
  assert.equal(canRegenerate(coupon('ON_HOLD')), true)
  for (const status of ['APPROVED', 'REJECTED', 'SUPERSEDED', 'EXPIRED']) assert.equal(canRegenerate(coupon(status)), false)
  assert.equal(canRegenerate({ suggestionType: 'MENU', status: 'PENDING' }), false)
  assert.equal(canRegenerate(undefined), false)
})

test('다시 추천 HTTP: 본문 { request } (앞뒤 공백 제거), 빈 문구 · 301자는 보내기 전에 막는다', async () => {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-only', sessionEpoch: 1 }),
    fetcher: async (url, options) => { calls.push({ url, options }); return { ok: true, status: 202, json: async () => ({ jobId: 9, status: 'PENDING' }) } } })
  const api = createCouponApi(transport.request)

  assert.deepEqual(await api.regenerate(11, 41, '  주말 오후로 바꿔 주세요 '), { jobId: 9, status: 'PENDING' })
  assert.equal(calls[0].url, '/api/stores/11/coupons/suggestions/41/regenerations')
  assert.equal(calls[0].options.method, 'POST')
  assert.deepEqual(JSON.parse(calls[0].options.body), { request: '주말 오후로 바꿔 주세요' })
  assert.throws(() => api.regenerate(11, 41, '   '), /바꾸고 싶은 점을 적어/)
  assert.throws(() => api.regenerate(11, 41, '가'.repeat(301)), /300자/)
  assert.doesNotThrow(() => api.regenerate(11, 41, '가'.repeat(300)))
  assert.throws(() => api.regenerate(11, null, '줄여 주세요'), /추천을 선택/)
})

test('POS 반영 결과: 서버 상태 그대로 완료 · 확인 · 플러그인 대기 · 실패 · 미지원을 나눈다', async () => {
  const { posSyncView } = await import('./promotionModel.js')
  const kind = (sync) => posSyncView(sync).kind
  assert.equal(kind({ posSyncStatus: 'SYNCED' }), 'done')
  assert.equal(kind({ posSyncStatus: 'PENDING', executionStatus: 'PENDING' }), 'waiting')
  assert.match(posSyncView({ posSyncStatus: 'PENDING', executionStatus: 'PENDING' }).title, /조건을 확인/)
  assert.match(posSyncView({ posSyncStatus: 'PENDING', executionStatus: 'CHECKING' }).title, /받아 가기를 기다려요/)   // 플러그인 대기 (#393)
  assert.equal(kind({ posSyncStatus: 'CHECKING' }), 'waiting')
  assert.equal(kind({ posSyncStatus: 'FAILED' }), 'failed')
  assert.equal(kind({ posSyncStatus: 'FAILED', retryable: true }), 'failed')
  assert.equal(kind({ posSyncStatus: 'FAILED', retryable: false }), 'blocked')   // 기간 만료 · 조건 변경: 다시 보내도 같다
  assert.equal(kind({ posSyncStatus: 'UNSUPPORTED' }), 'unsupported')
  assert.deepEqual([posSyncView({ posSyncStatus: 'SYNCED' }).current, posSyncView({ posSyncStatus: 'FAILED' }).failAt], [3, 2])
})

test('POS 반영 HTTP: 결과 조회 GET · 재시도 POST', async () => {
  const calls = []
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-only', sessionEpoch: 1 }),
    fetcher: async (url, options) => { calls.push({ url, options }); return { ok: true, status: 200, json: async () => ({ posSyncStatus: 'PENDING' }) } } })
  const api = createCouponApi(transport.request)
  await api.getPosSync(11, 7)
  await api.retryPosSync(11, 7)
  assert.deepEqual(calls.map((c) => [c.options.method ?? 'GET', c.url]), [
    ['GET', '/api/stores/11/coupons/7/pos-sync'],
    ['POST', '/api/stores/11/coupons/7/sync-retries'],
  ])
  assert.throws(() => api.retryPosSync(11, null), /쿠폰을 선택/)
})

test('POS 반영 시각은 한국 시간 날짜 · 시각만 ("기준" 없이), 없으면 null', async () => {
  const { posSyncedAtText } = await import('./promotionModel.js')
  assert.equal(posSyncedAtText('2026-12-02T07:03:00Z'), '12월 2일 16:03')
  assert.equal(posSyncedAtText('2026-12-02T15:30:00Z'), '12월 3일 00:30')   // 한국 날짜로 넘어간다
  assert.equal(posSyncedAtText(null), null)
})
