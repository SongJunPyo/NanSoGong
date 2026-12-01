import test from 'node:test'
import assert from 'node:assert/strict'
import { setImmediate } from 'node:timers'
import { QueryClient } from '@tanstack/react-query'
import { createExpenseApi } from '../../api/expense-server.js'
import { createApiTransport } from '../../api/auth-transport.js'
import { expenseBanksQueryOptions, expenseDuplicatesQueryOptions, expenseMutationOptions } from './expense-queries.js'

const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }
const range = { from: '2026-11-01', to: '2026-11-30' }
const page = { content: [], totalPages: 0, totalElements: 0, last: true }
const client = () => new QueryClient({ defaultOptions: { queries: { retry: false }, mutations: { retry: false } } })

test('거래 분류 → 출금 비용 등록(응답 유실·재시도) → 중복 후보 확인 → 해결 HTTP 흐름', async () => {
  const requests = [], saved = new Map()
  let lost = true, category = 'NEEDS_CHECK', record
  const api = createExpenseApi(async (url, options = {}) => {
    requests.push({ url, ...options })
    const body = options.body ? JSON.parse(options.body) : null
    if (url.endsWith('/category')) { category = body.category; return { category } }
    if (url.endsWith('/10/expenses')) {
      const key = options.headers['Idempotency-Key']
      if (!saved.has(key)) { record = { expenseId: 22, amount: '100.25', status: 'DUPLICATE_CANDIDATE', ...body }; saved.set(key, record) }
      if (lost) { lost = false; throw new Error('응답 유실') }
      return saved.get(key)
    }
    if (url.includes('duplicate-candidates')) return { ...page, content: [{ expenseId: 20 }], totalElements: 1 }
    if (url.endsWith('duplicate-resolutions')) { record.status = body.decision === 'SAME' ? 'EXCLUDED' : 'APPLIED'; return { ...record } }
    return { ...page, content: [{ bankTransactionId: 10, amount: '100.25', category }] }
  })
  const cache = client()
  const mutate = (command) => cache.getMutationCache().build(cache, expenseMutationOptions(api, scope, cache, () => scope)).execute(command)
  try {
    assert.equal((await cache.fetchQuery(expenseBanksQueryOptions(api, scope, range))).content[0].category, 'NEEDS_CHECK')
    await mutate({ type: 'classifyBank', bankId: 10, category: 'RENT' })
    const input = { category: 'RENT', periodStart: range.from, periodEnd: range.to, allocation: 'EVEN', memo: null }
    const command = { type: 'bankCreate', bankId: 10, input, key: 'stable-bank-retry' }
    await assert.rejects(mutate(command), /응답 유실/)
    assert.equal((await mutate(command)).expenseId, 22); assert.equal(saved.size, 1)
    assert.equal((await cache.fetchQuery(expenseDuplicatesQueryOptions(api, scope, 22))).content[0].expenseId, 20)
    await mutate({ type: 'duplicate', id: 22, input: { decision: 'SAME', targetExpenseId: 20 } })
    assert.equal(record.status, 'EXCLUDED')
    const posts = requests.filter((r) => r.url.endsWith('/10/expenses'))
    assert.equal(posts[0].headers['Idempotency-Key'], posts[1].headers['Idempotency-Key'])
    assert.equal(JSON.parse(posts[0].body).amount, undefined)
    assert.ok(requests.some((r) => r.url.endsWith('/22/duplicate-candidates?page=0&size=20')))
    assert.deepEqual(JSON.parse(requests.at(-1).body), { decision: 'SAME', targetExpenseId: 20 })
  } finally { cache.clear() }
})

test('기존 비용 연결·급여 분리 요청은 서버 계약에 맞게 원본 ID와 메모만 보낸다', async () => {
  const calls = [], api = createExpenseApi(async (url, opts) => { calls.push({ url, ...opts }); return {} })
  const cache = client()
  const mutate = (command) => cache.getMutationCache().build(cache, expenseMutationOptions(api, scope, cache, () => scope)).execute(command)
  try {
    await mutate({ type: 'bankLink', id: 8, bankId: 10 })
    await mutate({ type: 'payroll', id: 9, parts: [{ bankTransactionId: 10, memo: '직원 A' }, { bankTransactionId: 11, memo: null }] })
    assert.equal(calls[0].url, '/stores/11/sales/expenses/8/bank-transaction')
    assert.equal(calls[0].method, 'PUT'); assert.deepEqual(JSON.parse(calls[0].body), { bankTransactionId: 10 })
    assert.equal(calls[1].url, '/stores/11/sales/expenses/9/payroll-replacements')
    assert.equal(calls[1].method, 'PUT'); assert.equal(JSON.parse(calls[1].body).parts.length, 2)
    assert.throws(() => api.createExpenseFromBank(11, 10, {}, ''), /요청 번호/)
  } finally { cache.clear() }
})

test('출금·후보의 모든 조회 조건과 회원·매장·세션을 캐시 키에 포함하고 이전 결과로 대체하지 않는다', async () => {
  const options = expenseBanksQueryOptions({}, scope, range)
  for (const change of [{ storeId: 12 }, { memberId: 8 }, { sessionEpoch: 3 }]) assert.notDeepEqual(expenseBanksQueryOptions({}, { ...scope, ...change }, range).queryKey, options.queryKey)
  for (const change of [{ from: '2026-11-02' }, { to: '2026-11-29' }, { page: 1 }]) assert.notDeepEqual(expenseBanksQueryOptions({}, scope, { ...range, ...change }).queryKey, options.queryKey)
  assert.notDeepEqual(expenseDuplicatesQueryOptions({}, scope, 1, 0).queryKey, expenseDuplicatesQueryOptions({}, scope, 1, 1).queryKey)
  assert.notDeepEqual(expenseDuplicatesQueryOptions({}, scope, 1).queryKey, expenseDuplicatesQueryOptions({}, scope, 2).queryKey)
  assert.equal(expenseDuplicatesQueryOptions({}, scope, 1, 0, false).enabled, false)
  assert.equal(expenseBanksQueryOptions({}, { ...scope, memberId: null }, range).enabled, false)
  assert.equal(options.placeholderData, undefined)
  const signal = new AbortController().signal
  const api = createExpenseApi(async (_url, opts) => opts.signal)
  assert.equal(await expenseBanksQueryOptions(api, scope, range).queryFn({ signal }), signal)
  assert.equal(await expenseDuplicatesQueryOptions(api, scope, 22).queryFn({ signal }), signal)
})

test('실패해도 같은 범위 비용·월 확인·후보·이익·입출금을 재조회하고 다른 세션·매장은 유지한다', async () => {
  const cache = client()
  const base = ['sales', 'expenses', 7, 2, 11]
  const ownKeys = [[...base, 'banks'], [...base, 'duplicates', 1], [...base, 'confirmations', '2026-10'], ...['profit', 'costs', 'cashflow', 'cashflow-transactions'].map((key) => ['sales', key, 7, 2, 11])]
  const foreign = [['sales', 'expenses', 7, 2, 12], ['sales', 'cashflow', 7, 3, 11], ['sales', 'profit', 8, 2, 11]]
  for (const key of [...ownKeys, ...foreign]) cache.setQueryData(key, {})
  try {
    const opts = expenseMutationOptions({ linkExpenseBank: async () => { throw new Error('전송 후 응답 유실') } }, scope, cache, () => scope)
    await assert.rejects(cache.getMutationCache().build(cache, opts).execute({ type: 'bankLink', id: 8, bankId: 10 }))
    for (const key of ownKeys) assert.equal(cache.getQueryState(key).isInvalidated, true)
    for (const key of foreign) assert.equal(cache.getQueryState(key).isInvalidated, false)
  } finally { cache.clear() }
})

test('느린 출금 응답을 취소하고 변경 전 자료가 새 분류를 덮지 못하게 한다', async () => {
  const cache = client(); let finish, calls = 0
  const api = { getExpenseBankTransactions: async () => ++calls === 1 ? new Promise((r) => { finish = r }) : { category: 'RENT' }, classifyExpenseBank: async () => ({ category: 'RENT' }) }
  const opts = expenseBanksQueryOptions(api, scope, range)
  try {
    const old = cache.fetchQuery(opts).catch(() => null)
    await new Promise((r) => setImmediate(r))
    await cache.getMutationCache().build(cache, expenseMutationOptions(api, scope, cache, () => scope)).execute({ type: 'classifyBank', bankId: 10, category: 'RENT' })
    await cache.fetchQuery(opts); finish({ category: 'NEEDS_CHECK' }); await old
    assert.equal(cache.getQueryData(opts.queryKey).category, 'RENT')
  } finally { cache.clear() }
})

test('매장 전환 직전 저장은 전송하지 않고, 전송 뒤 세션 변경의 늦은 결과는 새 캐시를 건드리지 않는다', async () => {
  const cache = client(), changed = { ...scope, sessionEpoch: 3 }
  try {
    const blocked = expenseMutationOptions({ classifyExpenseBank: () => assert.fail('이전 매장으로 전송 금지') }, scope, cache, () => ({ ...scope, storeId: 12 }))
    await assert.rejects(cache.getMutationCache().build(cache, blocked).execute({ type: 'classifyBank', bankId: 10, category: 'RENT' }), /매장/)
    let done, current = scope
    const opts = expenseMutationOptions({ replaceExpensePayroll: () => new Promise((r) => { done = r }) }, scope, cache, () => current)
    const key = expenseBanksQueryOptions({}, changed, range).queryKey
    cache.setQueryData(key, { category: '새 세션' })
    const pending = cache.getMutationCache().build(cache, opts).execute({ type: 'payroll', id: 5, parts: [] })
    await new Promise((r) => setImmediate(r)); current = changed; done([]); await pending
    assert.equal(cache.getQueryState(key).isInvalidated, false)
    assert.equal(cache.getQueryData(key).category, '새 세션')
  } finally { cache.clear() }
})

test('403·409·503 서버 설명을 유지하고 조회 실패를 빈 목록이나 0원으로 만들지 않는다', async () => {
  for (const status of [403, 409, 503]) {
    const transport = createApiTransport({ base: '/api', getSession: () => ({ accessToken: 'test', sessionEpoch: 2 }), fetcher: async () => ({ ok: false, status, json: async () => ({ code: 'EXPENSE_TEST', message: '서버 검증 문구' }) }) })
    const api = createExpenseApi(transport.request)
    await assert.rejects(api.getExpenseBankTransactions(11, range), { status, code: 'EXPENSE_TEST', message: '서버 검증 문구' })
    await assert.rejects(api.resolveExpenseDuplicate(11, 22, { decision: 'SEPARATE' }), { status, message: '서버 검증 문구' })
  }
})
