import test from 'node:test'
import assert from 'node:assert/strict'
import { analysisAnnouncement, canRequestAnalysis, homeAnalysisView, jobFailureMessage, missingLabel, nextWatchedJobId, staleMessage, staleRunningJob, suggestionLink, suggestionTypes, topTasks } from './homeAnalysisModel.js'

const result = {
  dataAsOf: '2026-12-04T14:07:25+09:00', businessDate: '2026-12-04', summary: ['발주 제안 1건이 결정을 기다려요'],
  tasks: [{ type: 'PURCHASE', urgency: 'URGENT', title: 't1', reason: 'r', suggestionId: 1, suggestionStatus: 'PENDING' },
    { type: 'RECEIVING', urgency: 'NORMAL', title: 't2', reason: 'r', suggestionId: null, suggestionStatus: null }],
  conflicts: [], missing: [],
}
const section = (data) => ({ available: true, data: { businessDate: '2026-12-04', result: null, runningJob: null, failedJob: null, stale: false, staleReason: null, ...data } })

test('조회 중 · 브리핑 실패 · AI 칸만 실패를 나눈다', () => {
  assert.equal(homeAnalysisView({ pending: true }).kind, 'loading')
  assert.deepEqual(homeAnalysisView({ error: new Error('서버 오류') }), { kind: 'error', message: '서버 오류', retryable: true })
  const unavailable = homeAnalysisView({ section: { available: false, error: { code: 'HOME_AI_ANALYSIS_UNAVAILABLE', message: 'AI 분석을 불러오지 못했어요' } } })
  // AI 칸만 실패해도 브리핑만 다시 읽을 수 있다 (작업이 끝난 뒤 결과를 못 읽은 경우 등. AI 작업은 시작하지 않는다)
  assert.deepEqual(unavailable, { kind: 'error', message: 'AI 분석을 불러오지 못했어요', retryable: true })
})

test('결과 없음 · 진행 중 · 결과를 서버 값 그대로 보여 주고 결과가 있으면 다시 분석 버튼을 두지 않는다', () => {
  const empty = homeAnalysisView({ section: section({}) })
  assert.equal(empty.kind, 'empty')
  assert.equal(canRequestAnalysis(empty), true)
  const running = homeAnalysisView({ section: section({ runningJob: { jobId: 3, status: 'RUNNING' } }) })
  assert.equal(running.running.jobId, 3)
  assert.equal(canRequestAnalysis(running), false)
  const done = homeAnalysisView({ section: section({ result, resultFinishedAt: '2026-12-04T05:10:00Z' }) })
  assert.equal(done.kind, 'result')
  assert.equal(done.stale, false)
  assert.equal(canRequestAnalysis(done), false)
})

test('오래됨은 이유별 문구와 다시 분석 버튼을 준다', () => {
  const changed = homeAnalysisView({ section: section({ result, stale: true, staleReason: 'DATA_CHANGED' }) })
  assert.match(staleMessage(changed), /바뀌었어요/)
  assert.equal(canRequestAnalysis(changed), true)
  const passed = homeAnalysisView({ section: section({ result: { ...result, businessDate: '2026-12-03' }, stale: true, staleReason: 'DATE_PASSED' }) })
  assert.match(staleMessage(passed), /2026-12-03/)
  assert.equal(staleMessage(homeAnalysisView({ section: section({ result }) })), '')
})

test('실패한 작업은 이전 결과와 함께 문구를 주고, 시작 요청 오류는 서버 문구 그대로', () => {
  const failed = homeAnalysisView({ section: section({ result, failedJob: { jobId: 4, status: 'FAILED', errorCode: 'AI_SERVICE_NOT_CONFIGURED' } }) })
  assert.equal(failed.kind, 'result')
  assert.match(failed.failure, /연결되지 않았어요/)
  assert.equal(canRequestAnalysis(failed), true)
  const startFailed = homeAnalysisView({ section: section({}), startError: new Error('AI 분석을 요청하지 못했어요') })
  assert.equal(startFailed.failure, 'AI 분석을 요청하지 못했어요')
  assert.match(jobFailureMessage({ status: 'FAILED', errorCode: 'UNKNOWN_CODE' }), /끝내지 못했어요/)
  assert.match(jobFailureMessage({ status: 'FAILED', errorCode: 'TIMED_OUT' }), /제한 시간/)
})

test('지켜본 작업을 확인하지 못하면 진행 중으로 보지 않는다', () => {
  const job = { jobId: 5, status: 'RUNNING' }
  const lost = homeAnalysisView({ section: section({ runningJob: job }), job, overdue: true })
  assert.equal(lost.running, null)
  assert.match(lost.lost, /오래 걸려/)
  // 놓친 작업이 막 끝났을 수 있어 강제 다시 분석 대신 '다시 확인'만 둔다
  assert.equal(canRequestAnalysis(lost), false)
  assert.equal(canRequestAnalysis(homeAnalysisView({ section: section({ result, runningJob: job }), job, overdue: true })), false)
  // 조회 오류는 서버 문구 그대로, 없으면 기본 문구
  assert.equal(homeAnalysisView({ section: section({ runningJob: job }), job, jobError: new Error('이 매장에 접근할 수 없어요.') }).lost, '이 매장에 접근할 수 없어요.')
  assert.equal(homeAnalysisView({ section: section({ runningJob: job }), job, jobError: new Error('') }).lost, '진행 상태를 확인하지 못했어요.')
  const finished = homeAnalysisView({ section: section({}), job: { jobId: 5, status: 'FAILED', errorCode: 'GENERATION_FAILED' } })
  assert.match(finished.failure, /만들지 못했어요/)
})

test('제안 링크는 유형별 검토 화면으로만 가고 가리키는 제안이 없으면 null', () => {
  assert.equal(suggestionLink('COUPON', 7), '/promotions/7')
  assert.equal(suggestionLink('PURCHASE', 7), '/orders/recommendation')
  assert.equal(suggestionLink('MENU', 7), '/menu/recommendations?suggestionId=7')
  assert.equal(suggestionLink('RECEIVING', null), null)
  assert.equal(suggestionLink(undefined, 7), null)
  const types = suggestionTypes({ content: [{ suggestionId: 1, suggestionType: 'COUPON' }] }, null, { content: [{ suggestionId: 2, suggestionType: 'MENU' }] })
  assert.equal(types.get(1), 'COUPON')
  assert.equal(types.get(2), 'MENU')
  assert.equal(types.get(3), undefined)
})

test('지켜볼 작업: 다른 진행 중 작업으로 바꾸고, 끝나서 브리핑을 다시 읽으면 놓는다', () => {
  // 처음 들어옴 · 시작 응답만 있고 브리핑에는 아직 없음
  assert.equal(nextWatchedJobId(null, { runningJobId: 9, settledJobId: null }), 9)
  assert.equal(nextWatchedJobId(9, { runningJobId: null, settledJobId: null }), 9)
  // 작업 9가 끝나 브리핑을 다시 읽음 → 놓는다 (실패 문구는 서버 failedJob 만)
  assert.equal(nextWatchedJobId(9, { runningJobId: null, settledJobId: 9 }), null)
  // 다른 탭에서 다시 분석 → 새 진행 중 작업 12로 바꾼다 (끝나기 전이든 뒤든)
  assert.equal(nextWatchedJobId(9, { runningJobId: 12, settledJobId: 9 }), 12)
  assert.equal(nextWatchedJobId(9, { runningJobId: 12, settledJobId: null }), 12)
  // 다시 읽기에 실패해 끝난 작업이 진행 중으로 남아도 다시 지켜보지 않는다
  assert.equal(nextWatchedJobId(null, { runningJobId: 9, settledJobId: 9 }), null)
})

test('부족한 자료 · 할 일 자르기', () => {
  assert.equal(missingLabel('SALES_NOT_RECEIVED'), '오늘 판매 자료를 아직 받지 못했어요')
  assert.equal(missingLabel('NEW_CODE'), 'NEW_CODE')
  assert.equal(topTasks(result, 1).length, 1)
  assert.deepEqual(topTasks(null, 3), [])
})

test('작업이 끝났지만 브리핑을 아직 다시 읽지 못했으면 진행 중으로 두고 버튼을 보이지 않는다', () => {
  // 옛 브리핑(결과 없음 · 진행 중 7) + 작업 7 은 이미 성공
  const done = { jobId: 7, status: 'SUCCEEDED' }
  const settling = homeAnalysisView({ section: section({ runningJob: { jobId: 7, status: 'RUNNING' } }), job: done, settling: true })
  assert.equal(settling.busy, true)
  assert.equal(canRequestAnalysis(settling), false)
  // 오래된 결과가 있던 경우도 같다
  assert.equal(canRequestAnalysis(homeAnalysisView({ section: section({ result, stale: true, staleReason: 'DATA_CHANGED' }), job: done, settling: true })), false)
  // 다 읽으면 다시 계산
  assert.equal(homeAnalysisView({ section: section({ result }) }).busy, false)
  assert.equal(homeAnalysisView({ section: section({}), starting: true }).busy, true)
})

test('강제 새 작업(refresh)은 서버 값으로만 정하고 시작 요청 오류는 근거로 쓰지 않는다', () => {
  assert.equal(homeAnalysisView({ section: section({}) }).refresh, false)
  // 응답만 끊긴 시작 오류: 문구는 보이되 refresh=false (오늘 작업이 있으면 서버가 새로 만들지 않는다)
  const lostResponse = homeAnalysisView({ section: section({}), startError: new Error('연결이 끊겼어요') })
  assert.equal(lostResponse.failure, '연결이 끊겼어요')
  assert.equal(lostResponse.refresh, false)
  assert.equal(homeAnalysisView({ section: section({ failedJob: { jobId: 4, status: 'FAILED', errorCode: 'TIMED_OUT' } }) }).refresh, true)
  assert.equal(homeAnalysisView({ section: section({ result, stale: true, staleReason: 'DATA_CHANGED' }) }).refresh, true)
})

test('화면 읽기 프로그램 알림은 완료 · 결과 없음만 짧게 (진행 중 · 실패 · 조회 실패는 각자 status · alert)', () => {
  assert.match(analysisAnnouncement(homeAnalysisView({ section: section({ result }) })), /결과를 보여/)
  assert.match(analysisAnnouncement(homeAnalysisView({ section: section({}) })), /결과가 없어요/)
  assert.equal(analysisAnnouncement(homeAnalysisView({ section: section({}), starting: true })), '')
  assert.equal(analysisAnnouncement(homeAnalysisView({ section: section({ failedJob: { jobId: 4, status: 'FAILED' } }) })), '')
  assert.equal(analysisAnnouncement(homeAnalysisView({ pending: true })), '')
})

test('끝난 걸 아는 작업이 브리핑에 진행 중으로 남아 있는지 가린다', () => {
  const data = { runningJob: { jobId: 7, status: 'RUNNING' } }
  assert.equal(staleRunningJob(data, 7), true)
  assert.equal(staleRunningJob(data, null), false)
  assert.equal(staleRunningJob(data, 6), false)
  assert.equal(staleRunningJob({ runningJob: null }, 7), false)
  assert.equal(staleRunningJob(null, 7), false)
})
