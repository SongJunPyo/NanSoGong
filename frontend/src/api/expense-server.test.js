import test from 'node:test'
import assert from 'node:assert/strict'
import { setImmediate } from 'node:timers'
import { QueryClient } from '@tanstack/react-query'
import { createExpenseApi } from './expense-server.js'
import { createApiTransport } from './auth-transport.js'
import { expenseConfirmationsQueryOptions, expenseDetailQueryOptions, expenseListQueryOptions, expenseMutationOptions } from '../features/sales/expense-queries.js'

const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }
const range = { from: '2026-11-01', to: '2026-11-30' }
const input = { category: 'RENT', amount: '1000.25', periodStart: range.from, periodEnd: range.to, allocation: 'EVEN', memo: null }
const cache = () => new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })

test('비용 HTTP 흐름: 응답 유실 → 같은 키 재시도 → 목록·상세 → 수정·제외 → 월별 확인 저장/조회', async () => {
  const requests = [], records = new Map(), savedKeys = new Map()
  let loseFirstResponse = true, confirmation = 'UNCONFIRMED'
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-token', sessionEpoch: 2 }), fetcher: async (url, options) => {
    requests.push({ url, options })
    const pathname = new URL(url, 'http://test').pathname
    const body = options.body ? JSON.parse(options.body) : null
    let result
    if (pathname.endsWith('/confirmations/2026/11/RENT')) { confirmation = body.status; result = { status: confirmation } }
    else if (pathname.endsWith('/confirmations')) result = { confirmations: [{ category: 'RENT', status: confirmation }] }
    else if (options.method === 'POST') {
      const key = options.headers['Idempotency-Key']
      const id = savedKeys.get(key) ?? records.size + 1
      if (!savedKeys.has(key)) { savedKeys.set(key, id); records.set(id, { ...body, expenseId: id, storeId: 11, status: 'APPLIED' }) }
      result = records.get(id)
      if (loseFirstResponse) { loseFirstResponse = false; throw new Error('테스트용 응답 유실') }
    } else if (pathname.endsWith('/status')) { Object.assign(records.get(1), body); result = records.get(1) }
    else if (options.method === 'PUT') { Object.assign(records.get(1), body); result = records.get(1) }
    else if (pathname.endsWith('/1')) result = records.get(1)
    else result = { content: [...records.values()], totalElements: records.size, totalPages: 1, number: 0, last: true }
    return { ok: true, status: 200, json: async () => structuredClone(result) }
  } })
  const api = createExpenseApi(transport.request), client = cache()
  const mutate = (command) => client.getMutationCache().build(client, expenseMutationOptions(api, scope, client, () => scope)).execute(command)
  try {
    const command = { type: 'create', input, key: 'expense-retry-1' }
    await assert.rejects(mutate(command))
    const created = await mutate(command)
    assert.equal(created.expenseId, 1); assert.equal(records.size, 1)
    assert.equal((await client.fetchQuery(expenseListQueryOptions(api, scope, range))).content[0].amount, '1000.25')
    assert.equal((await client.fetchQuery(expenseDetailQueryOptions(api, scope, 1))).category, 'RENT')
    await mutate({ type: 'update', id: 1, input: { ...input, amount: '0' } })
    await mutate({ type: 'status', id: 1, status: 'EXCLUDED' })
    await mutate({ type: 'confirm', month: '2026-11', category: 'RENT', status: 'NOT_APPLICABLE' })
    assert.equal((await client.fetchQuery(expenseConfirmationsQueryOptions(api, scope, '2026-11'))).confirmations[0].status, 'NOT_APPLICABLE')
    assert.equal(records.get(1).status, 'EXCLUDED'); assert.equal(records.get(1).amount, '0')
    assert.equal(requests[0].options.headers['Idempotency-Key'], requests[1].options.headers['Idempotency-Key'])
    assert.ok(requests.some((r) => r.url.endsWith('/confirmations?year=2026&month=11')))
    for (const { options } of requests) assert.equal(options.headers.Authorization, 'Bearer test-token')
  } finally { client.clear() }
})

test('과거 비용 수정 후 전 기간 확인·원가·이익 캐시는 같은 회원·세션·매장만 갱신한다', async () => {
  const client = cache(), other = { ...scope, storeId: 12 }
  try {
    const keys = [expenseListQueryOptions({}, scope, range).queryKey,
      expenseConfirmationsQueryOptions({}, scope, '2026-11').queryKey, expenseConfirmationsQueryOptions({}, scope, '2026-12').queryKey,
      ['sales', 'profit', 7, 2, 11, range.from, range.to], ['sales', 'costs', 7, 2, 11, range.from, range.to]]
    const foreign = expenseListQueryOptions({}, other, range).queryKey
    for (const key of [...keys, foreign]) client.setQueryData(key, { confirmed: true })
    const opts = expenseMutationOptions({ updateExpense: async () => ({ ...input, periodStart: '2026-12-01' }) }, scope, client, () => scope)
    await client.getMutationCache().build(client, opts).execute({ type: 'update', id: 1, input })
    for (const key of keys) assert.equal(client.getQueryState(key).isInvalidated, true)
    assert.equal(client.getQueryState(foreign).isInvalidated, false)
  } finally { client.clear() }
})

test('매장·회원·세션·기간·분류·페이지별 캐시를 분리하고 권한 없으면 조회하지 않는다', () => {
  const options = expenseListQueryOptions({}, scope, range)
  for (const change of [{ storeId: 12 }, { memberId: 8 }, { sessionEpoch: 3 }]) assert.notDeepEqual(expenseListQueryOptions({}, { ...scope, ...change }, range).queryKey, options.queryKey)
  for (const change of [{ from: '2026-11-02' }, { category: 'RENT' }, { status: 'EXCLUDED' }, { page: 1 }]) assert.notDeepEqual(expenseListQueryOptions({}, scope, { ...range, ...change }).queryKey, options.queryKey)
  assert.equal(options.placeholderData, undefined)
  assert.equal(expenseListQueryOptions({}, { ...scope, storeId: null }, range).enabled, false)
  assert.equal(expenseListQueryOptions({}, { ...scope, memberId: null }, range).enabled, false)
  assert.equal(expenseConfirmationsQueryOptions({}, scope, '0000-01').enabled, false)
  assert.equal(expenseListQueryOptions({}, scope, range).staleTime, 0)
  assert.equal(expenseDetailQueryOptions({}, scope, 1).gcTime, 0)
  assert.equal(expenseDetailQueryOptions({}, scope, 1).refetchOnWindowFocus, false)
})

test('수정 전 시작한 느린 조회가 저장 후 새 목록을 덮어쓰지 않는다', async () => {
  const client = cache()
  let finishOld, calls = 0
  const api = { getExpenses: async () => ++calls === 1 ? new Promise((resolve) => { finishOld = resolve }) : { amount: 2000 }, updateExpense: async () => ({ amount: 2000 }) }
  const query = expenseListQueryOptions(api, scope, range)
  try {
    const old = client.fetchQuery(query).catch(() => null)
    await new Promise((r) => setImmediate(r))
    await client.getMutationCache().build(client, expenseMutationOptions(api, scope, client, () => scope)).execute({ type: 'update', id: 1, input })
    await client.fetchQuery(query)
    finishOld({ amount: 1000 }); await old
    assert.equal(client.getQueryData(query.queryKey).amount, 2000)
  } finally { client.clear() }
})

test('저장 직전 매장 전환은 전송을 막고, 전송 뒤 로그인 변경은 새 세션 캐시에 반영하지 않는다', async () => {
  const client = cache()
  try {
    const changed = { ...scope, sessionEpoch: 3 }
    const blocked = expenseMutationOptions({ createExpense: () => assert.fail('이전 세션 요청 금지') }, scope, client, () => changed)
    await assert.rejects(client.getMutationCache().build(client, blocked).execute({ type: 'create', input, key: 'retry' }), /로그인 정보/)
    let resolve, current = scope
    const key = expenseListQueryOptions({}, changed, range).queryKey
    client.setQueryData(key, { storeId: 11, label: '새 세션 자료' })
    const options = expenseMutationOptions({ createExpense: () => new Promise((done) => { resolve = done }) }, scope, client, () => current)
    const pending = client.getMutationCache().build(client, options).execute({ type: 'create', input, key: 'retry' })
    await new Promise((r) => setImmediate(r)); current = changed; resolve({ expenseId: 1 })
    await pending
    assert.equal(client.getQueryState(key).isInvalidated, false)
    assert.equal(client.getQueryData(key).label, '새 세션 자료')
  } finally { client.clear() }
})

test('양수 비용의 해당 없음 거절과 403 등 서버 오류를 그대로 전달한다', async () => {
  const api = createExpenseApi(async () => { throw Object.assign(new Error('양수 비용이 있어 해당 없음으로 확인할 수 없어요'), { status: 409, code: 'EXPENSE_POSITIVE_COST_EXISTS' }) })
  await assert.rejects(api.confirmExpenseMonth(11, '2026-11', 'RENT', 'NOT_APPLICABLE'), { code: 'EXPENSE_POSITIVE_COST_EXISTS' })
  assert.throws(() => api.getExpenses(11, { from: '2026-11-30', to: '2026-11-01' }), /종료일/)
  assert.throws(() => api.getExpenseConfirmations(11, '2026-13'), /월/)
  const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test-token', sessionEpoch: 2 }), fetcher: async () => ({ ok: false, status: 403, json: async () => ({ code: 'FORBIDDEN', message: '내 매장만 조회하거나 수정할 수 있어요' }) }) })
  await assert.rejects(createExpenseApi(transport.request).getExpense(99, 1), { status: 403, message: '내 매장만 조회하거나 수정할 수 있어요' })
})
