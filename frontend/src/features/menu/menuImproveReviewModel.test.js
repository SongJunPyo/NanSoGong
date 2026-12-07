import assert from 'node:assert/strict'
import test from 'node:test'
import { QueryClient } from '@tanstack/react-query'
import { loadMenuImproveReview, menuImproveFailed, menuImproveRequestIds } from './menuImproveReviewModel.js'

const queryRoot = ['menu', 1, 2, 3]

test('받은 추천 확인 → 후보 추가 → 새 후보만 시작하며 기존 결과와 작업을 유지한다', async () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } })
  const reads = []
  const starts = []
  const api = {
    getImproveSuggestions: async (storeId, menuId) => {
      assert.equal(storeId, 3)
      reads.push(menuId)
      return menuId === 10 ? [{ suggestionId: 100 }] : []
    },
    startImproveSuggestion: async (storeId, menuId) => {
      assert.equal(storeId, 3)
      starts.push(menuId)
      return { jobId: menuId + 1000 }
    },
    getImproveRunningJob: async () => ({ runningJob: null }),
  }
  const load = (menuIds, entries) => loadMenuImproveReview({ api, client, queryRoot, storeId: 3, menuIds, entries })
  try {
    const first = await load([10], [])
    assert.deepEqual(first, [{ menuId: 10, suggestionId: 100 }])
    const second = await load(menuImproveRequestIds([10, 20, 20], first), first)
    assert.deepEqual(second, [...first, { menuId: 20, jobId: 1020 }])
    // 받은 결과·진행 중 작업 모두 중복 시작하지 않는다.
    assert.deepEqual(menuImproveRequestIds([10, 20, 30], second), [30])
    const completed = second.map((entry) => entry.menuId === 20 ? { ...entry, status: 'SUCCEEDED', suggestionId: 200 } : entry)
    const third = await load(menuImproveRequestIds([10, 20, 30], completed), second)
    assert.deepEqual(third, [...second, { menuId: 30, jobId: 1030 }])
    assert.deepEqual(reads, [10, 20, 30])
    assert.deepEqual(starts, [20, 30])
    assert.deepEqual(menuImproveRequestIds([10, 20], completed), [])
  } finally { client.clear() }
})

test('새 후보의 조회 실패를 표시하고 해당 후보만 재시도하여 서버의 기존 결과를 재사용한다', async () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } })
  const error = new Error('추천을 불러오지 못했어요.')
  const previous = [{ menuId: 10, suggestionId: 100 }]
  let failed = true
  const starts = []
  const reads = []
  const api = {
    getImproveSuggestions: async (_, menuId) => {
      reads.push(menuId)
      if (failed) throw error
      return [{ suggestionId: 200 }]
    },
    startImproveSuggestion: async (_, menuId) => { starts.push(menuId) },
    getImproveRunningJob: async () => ({ runningJob: null }),
  }
  const load = (menuIds, entries) => loadMenuImproveReview({ api, client, queryRoot, storeId: 3, menuIds, entries })
  try {
    const result = await load([20], previous)
    assert.deepEqual(result, [...previous, { menuId: 20, error }])
    assert.equal(menuImproveFailed(result[1]), true)
    assert.equal(menuImproveFailed(undefined), false)
    assert.equal(menuImproveFailed({ status: 'RUNNING' }), false)
    for (const status of ['FAILED', 'CANCELED', 'SUPERSEDED']) assert.equal(menuImproveFailed({ status }), true)
    const retryIds = menuImproveRequestIds([10, 20], result)
    assert.deepEqual(retryIds, [20])
    failed = false
    assert.deepEqual(await load(retryIds, result), [...previous, { menuId: 20, suggestionId: 200 }])
    assert.deepEqual(reads, [20, 20])
    assert.deepEqual(starts, [])
  } finally { client.clear() }
})

test('받은 추천이 있어도 진행 중인 작업(05:00 자동 시작 등)이 있으면 그 작업을 이어 가고, 추천이 없으면 진행 중 작업을 묻지 않는다 (#574)', async () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } })
  const runningAsked = []
  const starts = []
  const api = {
    // 10: 예전 추천 + 진행 중 작업, 20: 예전 추천만, 30: 추천 없음
    getImproveSuggestions: async (_, menuId) => (menuId === 30 ? [] : [{ suggestionId: menuId * 10 }]),
    getImproveRunningJob: async (storeId, menuId, { signal } = {}) => {
      assert.equal(storeId, 3)
      assert.ok(signal instanceof AbortSignal)   // 목록 조회처럼 취소 신호를 넘긴다
      runningAsked.push(menuId)
      return { runningJob: menuId === 10 ? { jobId: 501, status: 'RUNNING' } : null }
    },
    startImproveSuggestion: async (_, menuId) => { starts.push(menuId); return { jobId: 900 + menuId } },
  }
  try {
    const result = await loadMenuImproveReview({ api, client, queryRoot, storeId: 3, menuIds: [10, 20, 30], entries: [] })
    assert.deepEqual(result, [{ menuId: 10, jobId: 501 }, { menuId: 20, suggestionId: 200 }, { menuId: 30, jobId: 930 }])
    assert.deepEqual(runningAsked, [10, 20])
    assert.deepEqual(starts, [30])
    // 이어 받은 작업이 실패하면 다시 확인 대상이고, 다시 확인하면 진행 중 작업이 없어 예전 추천을 보여 준다
    assert.deepEqual(menuImproveRequestIds([10, 20, 30], [{ ...result[0], status: 'FAILED' }, result[1], result[2]]), [10])
  } finally { client.clear() }
})

test('진행 중 작업 조회가 실패해도 그 메뉴를 오류로 바꾸지 않고 받은 추천을 보여 준다', async () => {
  const client = new QueryClient({ defaultOptions: { queries: { retry: false, gcTime: Infinity } } })
  const api = {
    getImproveSuggestions: async () => [{ suggestionId: 100 }],
    getImproveRunningJob: async () => { throw new Error('잠시 후 다시 시도해 주세요.') },
    startImproveSuggestion: async () => { throw new Error('시작하면 안 된다') },
  }
  try {
    const result = await loadMenuImproveReview({ api, client, queryRoot, storeId: 3, menuIds: [10], entries: [] })
    assert.deepEqual(result, [{ menuId: 10, suggestionId: 100 }])
    assert.equal(menuImproveFailed(result[0]), false)
  } finally { client.clear() }
})
