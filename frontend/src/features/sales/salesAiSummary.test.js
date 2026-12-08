import assert from 'node:assert/strict'
import test from 'node:test'
import { QueryClient } from '@tanstack/react-query'
import { createSalesApi } from '../../api/sales-server.js'
import { salesAnalysisQueryOptions } from './sales-queries.js'
import { ANALYSIS_ACTION_CATEGORIES, actionLink, analysisView, filterAnalysisActions, missingLabels, sheetRequestPage, shouldStartActions } from './salesAnalysisModel.js'
import { aiJobNotice } from '../../store/useAiJobNoticeStore.js'

test('기간별 저장 보고서 조회 → 제안 분류 선택 → 기존 검토 경로, 서버 값과 부족 자료 유지', async () => {
  const period = { from: '2026-11-26', to: '2026-12-02', compareFrom: '2026-11-19', compareTo: '2026-11-25' }
  const actions = [
    { type: 'PURCHASE', title: '발주 검토', reason: '서버 근거', suggestionId: 10, suggestionStatus: 'ON_HOLD' },
    { type: 'COUPON', title: '한가한 시간 혜택', reason: '서버 근거', suggestionId: 11, suggestionStatus: 'PENDING' },
    { type: 'MENU', title: '메뉴 확인', reason: '서버 근거', suggestionId: null },
    { type: 'REVIEW', title: '비용 기록 확인', reason: '확인하지 않은 비용', suggestionId: null },
  ]
  const stored = { result: { dataAsOf: '2026-12-02T09:00:00+09:00', causes: [{ kind: 'POSSIBLE', observed: '같이 나타난 변화', basis: '인과 단정 아님' }], actions, missing: ['EXPENSE_UNCONFIRMED'] }, resultFinishedAt: '2026-12-02T09:05:00+09:00', stale: true, runningJob: null }
  const snapshot = structuredClone(stored)
  const requests = []
  const api = createSalesApi(async (path) => { requests.push(path); return structuredClone(stored) })
  const cache = new QueryClient()
  try {
    const data = await cache.fetchQuery(salesAnalysisQueryOptions(api, { memberId: 7, sessionEpoch: 2, storeId: 11 }, period))
    const view = analysisView({ data })
    assert.equal(view.kind, 'result')
    assert.equal(view.stale, true)
    assert.deepEqual(missingLabels(view.result.missing), ['분석 기간에 확인하지 않은 비용이 있어요'])
    const selected = filterAnalysisActions(view.result.actions, 'COUPON')
    assert.equal(selected.length, 1)
    assert.equal(selected[0].suggestionStatus, 'PENDING')
    assert.equal(actionLink(selected[0]).to, '/promotions/11')
    assert.equal(actionLink(filterAnalysisActions(view.result.actions, 'REVIEW')[0]), null)
    assert.deepEqual(view.result.actions, snapshot.result.actions)
    assert.deepEqual(stored, snapshot)
    assert.equal(requests.length, 1) // 분류 선택은 추가 AI 생성·조회 요청을 하지 않는다.
    const params = new URL(requests[0], 'https://test.invalid').searchParams
    for (const [key, value] of Object.entries(period)) assert.equal(params.get(key), value)
  } finally { cache.clear() }
})

test('전체 포함 다섯 분류, 빈 분류와 새 유형을 숨김 없이 처리한다', () => {
  assert.deepEqual(ANALYSIS_ACTION_CATEGORIES.map((item) => item.label), ['전체', '발주', '쿠폰', '메뉴', '자료 확인'])
  const actions = [{ type: 'COUPON', title: '혜택' }, { type: 'UNKNOWN', title: '새 유형' }]
  assert.equal(filterAnalysisActions(actions).length, 2)
  assert.deepEqual(filterAnalysisActions(actions, 'MENU'), [])
  assert.deepEqual(filterAnalysisActions([], 'ALL'), [])
  assert.equal(filterAnalysisActions(actions, 'COUPON')[0], actions[0])
})

test('저장된 세트·콤보 운영 제안은 모든 분류에서 제외하고 개별 메뉴·쿠폰과 원본은 유지한다', () => {
  const actions = [
    { type: 'MENU', title: '아침 세트 메뉴를 검토해요' },
    { type: 'MENU', title: '메뉴 검토', reason: '커피와 베이커리를 세트로 묶어 보세요.' },
    { type: 'COUPON', title: 'Breakfast combo 할인' },
    { type: 'MENU', title: '라떼 레시피 개선' },
    { type: 'COUPON', title: '오후 라떼 쿠폰' },
  ]
  const original = structuredClone(actions)
  assert.deepEqual(filterAnalysisActions(actions), actions.slice(3))
  assert.deepEqual(filterAnalysisActions(actions, 'MENU'), [actions[3]])
  assert.deepEqual(filterAnalysisActions(actions, 'COUPON'), [actions[4]])
  assert.deepEqual(actions, original)
})

test('AI 도우미 알림에서 진단 팝업을 열면 운영 제안을 새로 요청하지 않는다', () => {
  const entry = { from: '2026-12-01', to: '2026-12-07', compareFrom: '2026-11-24', compareTo: '2026-11-30' }
  const openedPage = (notice) => sheetRequestPage(new URL(notice.link, 'https://test.invalid').searchParams.get('aiSheet'))
  const sheet = { open: true, current: true, fetching: false, busy: false, awaiting: false, requested: false }
  // 운영 제안 실패: 새로 그려진 카드는 실패한 작업을 몰라 운영 제안을 결과 없음으로 본다 → 첫 장만 열어 요청하지 않는다
  const empty = analysisView({ data: { result: null } })
  const failedPage = openedPage(aiJobNotice('SALES_ACTIONS', { jobId: 10, status: 'FAILED' }, entry))
  assert.equal(failedPage, 0)
  assert.equal(shouldStartActions({ ...sheet, page: failedPage, view: empty }), false)
  assert.equal(shouldStartActions({ ...sheet, page: 1, view: empty }), true) // 둘째 장을 열었다면 새 작업이 시작됐다
  // 운영 제안 성공: 둘째 장을 열고 저장된 제안을 보여 준다
  const donePage = openedPage(aiJobNotice('SALES_ACTIONS', { jobId: 11, status: 'SUCCEEDED' }, entry))
  assert.equal(donePage, 1)
  assert.equal(shouldStartActions({ ...sheet, page: donePage, view: analysisView({ data: { result: { actions: [] } } }) }), false)
  assert.equal(shouldStartActions({ ...sheet, page: donePage, view: empty, fetching: true }), false) // 결과를 읽는 중에도 요청하지 않는다
  // 매출 진단 알림은 성공 · 실패 모두 첫 장
  for (const status of ['SUCCEEDED', 'FAILED']) assert.equal(openedPage(aiJobNotice('SALES_DIAGNOSIS', { jobId: 12, status }, entry)), 0)
})
