import assert from 'node:assert/strict'
import test from 'node:test'
import { QueryClient } from '@tanstack/react-query'
import { createFinanceApi } from '../../api/finance-server.js'
import { financeAccountMutationOptions, financeAccountsQueryOptions } from './account-queries.js'

const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }

test('계좌 조회 → 포함 설정 저장 → 재조회: 가린 기록과 명시적 boolean만 전달한다', async () => {
  const calls = []
  const account = { accountId: 99, alias: '정산 통장', institutionName: '시연 은행', accountMask: '100-***-0001', included: true, status: 'CLOSED' }
  const api = createFinanceApi(async (path, options = {}) => {
    calls.push({ path, ...options })
    if (options.method === 'PATCH') { Object.assign(account, JSON.parse(options.body)); return { ...account } }
    return { source: 'STORED_RECORDS', accounts: { content: [{ ...account }], page: { totalPages: 1, number: 0 } }, connections: [] }
  })
  const client = new QueryClient()
  try {
    const first = await client.fetchQuery(financeAccountsQueryOptions(api, scope))
    assert.equal(first.accounts.content[0].included, true)
    const action = financeAccountMutationOptions(api, scope, client, () => scope)
    await action.onMutate()
    const saved = await action.mutationFn({ accountId: 99, included: false })
    await action.onSettled(saved, null)
    assert.equal(saved.included, false)
    assert.equal(saved.status, 'CLOSED')
    assert.equal((await client.fetchQuery(financeAccountsQueryOptions(api, scope))).accounts.content[0].included, false)
    assert.equal(calls[0].path, '/stores/11/sales/bank-accounts?page=0&size=20')
    assert.equal(calls[1].path, '/stores/11/sales/bank-accounts/99')
    assert.deepEqual(JSON.parse(calls[1].body), { included: false })
    assert.equal(saved.accountMask, '100-***-0001')
    assert.equal('balance' in saved, false)
  } finally { client.clear() }
})

test('포함 설정 저장 결과가 유실돼도 계좌·입출금·비용 후보를 재조회하고 원가·이익은 유지한다', async () => {
  const client = new QueryClient()
  const suffix = [scope.memberId, scope.sessionEpoch, scope.storeId]
  const keys = [['finance', 'accounts', ...suffix, 0], ['sales', 'cashflow', ...suffix, '2026-12-01'], ['sales', 'cashflow-transactions', ...suffix], ['sales', 'expenses', ...suffix, 'banks'], ['sales', 'profit', ...suffix], ['sales', 'cashflow', 7, 2, 12]]
  keys.forEach((key) => client.setQueryData(key, { stored: true }))
  const api = createFinanceApi(async () => { throw new Error('응답 유실') })
  try {
    const action = financeAccountMutationOptions(api, scope, client, () => scope)
    await assert.rejects(action.mutationFn({ accountId: 99, included: false }), /응답 유실/)
    await action.onSettled(null, new Error('응답 유실'))
    assert.deepEqual(keys.map((key) => client.getQueryState(key).isInvalidated), [true, true, true, true, false, false])
  } finally { client.clear() }
})

test('회원·세션·매장·페이지가 바뀌면 이전 계좌를 쓰지 않고 늦은 저장 응답도 새 매장에 반영하지 않는다', async () => {
  const api = createFinanceApi(async () => { throw new Error('호출하면 안 됨') })
  const original = financeAccountsQueryOptions(api, scope)
  for (const other of [{ ...scope, memberId: 8 }, { ...scope, sessionEpoch: 3 }, { ...scope, storeId: 12 }]) {
    assert.notDeepEqual(original.queryKey, financeAccountsQueryOptions(api, other).queryKey)
    const invalidated = []
    const action = financeAccountMutationOptions(api, scope, { invalidateQueries: (value) => invalidated.push(value) }, () => other)
    assert.throws(() => action.mutationFn({ accountId: 99, included: false }), /바뀌었어요/)
    await action.onSettled()
    assert.equal(invalidated.length, 0)
  }
  assert.notDeepEqual(original.queryKey, financeAccountsQueryOptions(api, scope, 1).queryKey)
  assert.equal(financeAccountsQueryOptions(api, scope, 0, false).enabled, false)
})

test('잘못된 식별자·페이지·설정은 요청 전에 막고 서버 오류를 목업으로 대체하지 않는다', async () => {
  let calls = 0
  const api = createFinanceApi(async () => { calls++; throw new Error('계좌 조회 실패') })
  for (const value of [null, 0, '../1', 'abc']) assert.throws(() => api.getFinanceAccounts(value), /확인해 주세요/)
  assert.throws(() => api.getFinanceAccounts(11, { page: -1 }), /페이지/)
  assert.throws(() => api.getFinanceAccounts(11, { size: 101 }), /페이지/)
  assert.throws(() => api.setFinanceAccountIncluded(11, 99, 'false'), /포함 여부/)
  assert.equal(calls, 0)
  await assert.rejects(api.getFinanceAccounts(11), /계좌 조회 실패/)
})
