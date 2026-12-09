import assert from 'node:assert/strict'
import test from 'node:test'
import {
  actionLink, analysisDefaultRange, analysisPeriod, analysisView, causeKind, endedPeriod, jobFailureMessage, missingLabels, suggestionStatusLabel,
} from './salesAnalysisModel.js'

const result = { dataAsOf: '2026-12-01T09:00:00+09:00', causes: [], actions: [], missing: [] }

test('접수 후 시작되지 않은 작업의 대기 초과는 실행 중·성공·실패로 꾸미지 않고 이전 결과를 보존한다', () => {
  const pending = { jobId: 29, status: 'PENDING' }
  const view = analysisView({ data: { result, stale: true }, job: pending, overdue: true })
  assert.equal(view.running, null)
  assert.equal(view.kind, 'result')
  assert.equal(view.result, result)
  assert.match(view.lost, /아직 분석이 시작되지 않았어요/)
  assert.equal(view.failure, '')
  assert.equal(pending.status, 'PENDING')
})

test('분석 비교 기간: 이번 달(1일 ~ 어제)은 지난달 같은 날까지, 직접 지정은 바로 앞 같은 길이', () => {
  assert.deepEqual(analysisPeriod({ from: '2026-12-01', to: '2026-12-02' }, '2026-12-03'),
    { from: '2026-12-01', to: '2026-12-02', compareFrom: '2026-11-01', compareTo: '2026-11-02' })
  assert.deepEqual(analysisPeriod({ from: '2026-11-01', to: '2026-11-30' }, '2026-12-03'),
    { from: '2026-11-01', to: '2026-11-30', compareFrom: '2026-10-02', compareTo: '2026-10-31' })
  // 3월 31일까지의 이번 달 → 2월 말일로 맞춘다
  assert.deepEqual(analysisPeriod({ from: '2026-03-01', to: '2026-03-31' }, '2026-04-01'),
    { from: '2026-03-01', to: '2026-03-31', compareFrom: '2026-02-01', compareTo: '2026-02-28' })
})

test('분석은 어제까지만: 기본 기간은 1일 ~ 어제(1일이면 지난달 전체), 오늘에 걸치면 어제로 자르고 오늘뿐이면 null', () => {
  assert.deepEqual(analysisDefaultRange('2026-12-03'), { from: '2026-12-01', to: '2026-12-02' })
  assert.deepEqual(analysisDefaultRange('2027-01-01'), { from: '2026-12-01', to: '2026-12-31' })
  // 1일 ~ 오늘을 고르면 1일 ~ 어제로 자르고, 이번 달 규칙(지난달 같은 날)으로 비교한다
  assert.deepEqual(analysisPeriod({ from: '2026-12-01', to: '2026-12-03' }, '2026-12-03'),
    { from: '2026-12-01', to: '2026-12-02', compareFrom: '2026-11-01', compareTo: '2026-11-02' })
  assert.equal(analysisPeriod({ from: '2026-12-03', to: '2026-12-03' }, '2026-12-03'), null)
  assert.equal(analysisPeriod({ from: '2026-12-01', to: '2026-12-01' }, '2026-12-01'), null)
})

test('요약 카드 기간: 어제까지면 그대로, 오늘에 걸치면 어제까지 자르고 비교 기간을 바로 앞 같은 길이로, 오늘뿐이면 null', () => {
  const week = { from: '2026-11-20', to: '2026-11-26', compareFrom: '2026-11-13', compareTo: '2026-11-19' }
  assert.equal(endedPeriod(week, '2026-12-03'), week)
  assert.deepEqual(endedPeriod({ from: '2026-11-27', to: '2026-12-03', compareFrom: '2026-11-20', compareTo: '2026-11-26' }, '2026-12-03'),
    { from: '2026-11-27', to: '2026-12-02', compareFrom: '2026-11-21', compareTo: '2026-11-26' })
  assert.equal(endedPeriod({ from: '2026-12-03', to: '2026-12-03', compareFrom: '2026-12-02', compareTo: '2026-12-02' }, '2026-12-03'), null)
})

test('결과가 없으면 empty, 있으면 result 와 stale 을 그대로', () => {
  assert.equal(analysisView({ isLoading: true }).kind, 'loading')
  assert.deepEqual(analysisView({ error: new Error('내 매장만 조회하거나 수정할 수 있어요') }).message, '내 매장만 조회하거나 수정할 수 있어요')
  assert.equal(analysisView({ data: { result: null, stale: false, runningJob: null } }).kind, 'empty')
  const view = analysisView({ data: { result, stale: true, resultFinishedAt: '2026-12-01T00:05:00Z', runningJob: null } })
  assert.equal(view.kind, 'result')
  assert.equal(view.stale, true)
  assert.equal(view.running, null)
  assert.equal(analysisView({ data: { result: null, stale: true } }).stale, false)   // 결과 없이 오래됨은 없다
})

test('진행 중: 이 화면에서 시작한 작업, 없으면 다시 들어왔을 때 서버가 준 진행 중 작업', () => {
  const runningJob = { jobId: 9, status: 'RUNNING' }
  assert.equal(analysisView({ data: { result, runningJob } }).running, runningJob)
  const mine = { jobId: 10, status: 'PENDING' }
  assert.equal(analysisView({ data: { result, runningJob }, job: mine }).running, mine)
  // 정리 전에 기한이 지나 FAILED 로 보이는 작업은 진행 중이 아니다
  assert.equal(analysisView({ data: { result: null, runningJob: { jobId: 9, status: 'FAILED', errorCode: 'TIMED_OUT' } } }).running, null)
})

test('작업 조회 실패 · 기다린 시간 초과면 진행 중으로 보지 않고 다시 확인 문구를 준다', () => {
  const job = { jobId: 10, status: 'RUNNING' }
  const failed = analysisView({ data: { result, runningJob: null }, job, jobError: new Error('네트워크 오류') })
  assert.equal(failed.running, null)
  assert.match(failed.lost, /진행 상태를 확인하지 못했어요/)
  assert.equal(failed.kind, 'result')
  assert.match(analysisView({ data: { result: null }, job, overdue: true }).lost, /오래 걸려/)
  // 끝난 작업이면 조회 실패여도 lost 가 아니다
  assert.equal(analysisView({ data: { result }, job: { jobId: 10, status: 'SUCCEEDED' }, jobError: new Error('x') }).lost, '')
  assert.equal(analysisView({ data: { result }, job }).running, job)
})

test('지켜본 작업이 실패하면 이전 결과는 두고 실패 문구를 보여 준다', () => {
  const view = analysisView({ data: { result, runningJob: null }, job: { jobId: 10, status: 'FAILED', errorCode: 'TIMED_OUT' } })
  assert.equal(view.kind, 'result')
  assert.match(view.failure, /제한 시간/)
  assert.equal(analysisView({ data: { result }, job: { status: 'SUCCEEDED' } }).failure, '')
  // 시작 실패(미연결 503 등)는 서버 문구 그대로
  assert.equal(analysisView({ data: { result: null }, startError: new Error('AI 서비스에 연결하지 못했어요') }).failure, 'AI 서비스에 연결하지 못했어요')
  assert.match(jobFailureMessage({ status: 'FAILED', errorCode: 'UNKNOWN' }), /끝내지 못했어요/)
  assert.match(jobFailureMessage({ status: 'CANCELED' }), /취소/)
})

test('운영 제안 이동: 기존 제안이면 그 제안, 아니면 목록. 자료 확인은 이동 없음', () => {
  assert.deepEqual(actionLink({ type: 'COUPON', suggestionId: 123 }).to, '/promotions/123')
  assert.deepEqual(actionLink({ type: 'COUPON', suggestionId: null }).to, '/promotions')
  assert.equal(actionLink({ type: 'PURCHASE', suggestionId: 5 }).to, '/orders/recommendation/5')
  assert.equal(actionLink({ type: 'PURCHASE', suggestionId: null }).to, '/orders/recommendation')
  assert.equal(actionLink({ type: 'MENU', suggestionId: null }).to, '/menu/recommendations')
  assert.equal(actionLink({ type: 'MENU', suggestionId: 179 }).to, '/menu/recommendations?suggestionId=179')
  assert.equal(actionLink({ type: 'REVIEW', suggestionId: null }), null)
  assert.equal(suggestionStatusLabel('APPROVED'), '승인됨')
  assert.equal(suggestionStatusLabel(null), '')
})

test('원인 종류 · 부족한 자료: 모르는 값은 단정하지 않는 쪽으로', () => {
  assert.equal(causeKind('OBSERVED').label, '확인된 변화')
  assert.match(causeKind('UNKNOWN').label, /단정하지 않아요/)
  assert.deepEqual(missingLabels(['SALES_NOT_RECEIVED', 'COMPARE_EXPENSE_UNCONFIRMED']),
    ['분석 기간에 판매 자료를 받지 못한 날이 있어요', '비교 기간에 확인하지 않은 비용이 있어요'])
  assert.equal(missingLabels(['POS_NOT_RECEIVED:2026-11-12']).length, 1)
  assert.deepEqual(missingLabels(), [])
})
