import assert from 'node:assert/strict'
import test from 'node:test'
import { createMenuApi } from '../../api/menu-server.js'
import { createApiTransport } from '../../api/auth-transport.js'
import { actionLink } from '../sales/salesAnalysisModel.js'
import { loadMenuSuggestionReview, menuSuggestionId, menuSuggestionReviewTarget, withoutMenuSuggestion } from './menuSuggestionReviewModel.js'

test('과거 시연 제안: 매출 링크 → 정확한 버전 조회 → 저장 내용 검토, 제안·상태·버전은 보존', async () => {
  const stored = { suggestionId: 179, suggestionType: 'MENU', workflowKey: 'menu-5-1', version: 1,
    status: 'PENDING', title: '아침 세트 (아메리카노 + 베이글) 6,500원',
    payload: { name: '아침 세트', price: 6500, componentNames: ['아메리카노', '베이글'], hours: ['07:00', '10:00'] } }
  const before = structuredClone(stored)
  const calls = []
  const signal = new AbortController().signal
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-access', sessionEpoch: 1 }),
    fetcher: async (url, options) => { calls.push({ url, options }); return { ok: true, status: 200, json: async () => stored } } })
  const url = new URL(actionLink({ type: 'MENU', suggestionId: stored.suggestionId }).to, 'https://example.test')
  const result = await loadMenuSuggestionReview(createMenuApi(transport.request), 5, menuSuggestionId(url.searchParams.get('suggestionId')), { signal })
  assert.equal(url.pathname, '/menu/recommendations')
  assert.equal(calls.length, 1)
  assert.equal(calls[0].url, '/api/stores/5/agent/suggestions/179')
  assert.equal(calls[0].options.method ?? 'GET', 'GET')
  assert.equal(calls[0].options.signal, signal)
  assert.deepEqual(menuSuggestionReviewTarget(result, 5), { kind: 'SAVED' })
  assert.deepEqual(result, before)
  assert.deepEqual(stored, before)
})

test('현재 신메뉴·개선 추천은 각 기존 상세를 사용하고 모르는 업무는 저장 원문으로 남긴다', () => {
  assert.deepEqual(menuSuggestionReviewTarget({ workflowKey: 'new-menu:store:5' }, 5), { kind: 'NEW' })
  assert.deepEqual(menuSuggestionReviewTarget({ workflowKey: 'menu-improve:menu:41' }, 5), { kind: 'IMPROVE', menuId: 41 })
  for (const workflowKey of ['new-menu:store:6', 'menu-improve:menu:0', 'recipe-draft:menu:41', null]) {
    assert.deepEqual(menuSuggestionReviewTarget({ workflowKey }, 5), { kind: 'SAVED' })
  }
})

test('잘못된 제안 번호는 조회하지 않는다', async () => {
  assert.equal(menuSuggestionId('179'), 179)
  for (const raw of [null, '', '0', '-1', '1.5', '1e2', ' 179', '0179', '9007199254740992', 'abc']) assert.equal(menuSuggestionId(raw), null)
  let requested = false
  await assert.rejects(loadMenuSuggestionReview({ getSuggestion: () => { requested = true } }, 5, null), /번호가 올바르지/)
  assert.equal(requested, false)
})

test('닫기·매장 전환 URL 정리: 모든 제안 번호를 제거하고 다른 조건과 원본은 보존한다', () => {
  const original = new URLSearchParams('tab=review&suggestionId=179&suggestionId=180&filter=메뉴')
  const cleaned = withoutMenuSuggestion(original)
  assert.equal(cleaned.has('suggestionId'), false)
  assert.equal(cleaned.get('tab'), 'review')
  assert.equal(cleaned.get('filter'), '메뉴')
  assert.deepEqual(original.getAll('suggestionId'), ['179', '180'])
  assert.equal(withoutMenuSuggestion(new URLSearchParams()).toString(), '')
})

test('권한·미존재·네트워크 오류를 빈 목록이나 다른 추천으로 바꾸지 않는다', async () => {
  for (const status of [403, 404, 503]) {
    const error = Object.assign(new Error(`조회 실패 ${status}`), { status })
    await assert.rejects(loadMenuSuggestionReview({ getSuggestion: async () => { throw error } }, 6, 179), (actual) => actual === error)
  }
  for (const response of [null, { suggestionId: 180, suggestionType: 'MENU' }, { suggestionId: 179, suggestionType: 'COUPON' }]) {
    await assert.rejects(loadMenuSuggestionReview({ getSuggestion: async () => response }, 5, 179), /메뉴 추천을 찾을 수/)
  }
})
