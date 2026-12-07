import test from 'node:test'
import assert from 'node:assert/strict'
import { analysisSettingsKey, weeklyAnalysisKey, weeklyAnalysisQueryOptions } from './weekly-analysis-queries.js'

const scope = { memberId: 11, epoch: 3, storeId: 22 }

test('주간 조회는 공통 epoch로 캐시를 분리하고 저장 결과를 10분 재사용한다', async () => {
  const calls = []
  const api = { getWeeklyAnalysis: async (...args) => { calls.push(args); return { status: 'SUCCESS' } } }
  const options = weeklyAnalysisQueryOptions(api, scope)
  const controller = new AbortController()
  assert.deepEqual(options.queryKey, ['sales', 'weekly-analysis', 11, 3, 22])
  assert.deepEqual(analysisSettingsKey(scope), ['sales', 'analysis-settings', 11, 3, 22])
  assert.notDeepEqual(weeklyAnalysisKey(scope), weeklyAnalysisKey({ ...scope, epoch: 4 }))
  assert.notDeepEqual(weeklyAnalysisKey(scope), weeklyAnalysisKey({ ...scope, memberId: 12 }))
  assert.notDeepEqual(weeklyAnalysisKey(scope), weeklyAnalysisKey({ ...scope, storeId: 23 }))
  assert.equal(options.staleTime, 600_000)
  assert.equal(options.enabled, true)
  assert.equal(weeklyAnalysisQueryOptions(api, { ...scope, storeId: null }).enabled, false)
  await options.queryFn({ signal: controller.signal })
  assert.deepEqual(calls, [[22, { signal: controller.signal }]])
})

test('주간 작업 진행 중만 2초 조회하고 완료·대기·오류에는 10분 간격을 적용한다', () => {
  const { refetchInterval } = weeklyAnalysisQueryOptions({}, scope)
  const query = (status, result) => ({ state: { status, data: result ? { status: result } : undefined } })
  assert.equal(refetchInterval(query('success', 'RUNNING')), 2_000)
  for (const status of ['SUCCESS', 'FAILED', 'SCHEDULED', 'PENDING', 'WAITING_FOR_DATA', 'INSUFFICIENT_DATA', 'NOT_CONNECTED']) {
    assert.equal(refetchInterval(query('success', status)), 600_000)
  }
  assert.equal(refetchInterval(query('error', 'RUNNING')), 600_000)
  assert.equal(refetchInterval(query('pending')), 600_000)
})
