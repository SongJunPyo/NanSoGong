import test from 'node:test'
import assert from 'node:assert/strict'
import { QueryClient } from '@tanstack/react-query'
import { createFinanceApi } from '../../api/finance-server.js'
import { financeGuidanceQueryOptions, financeProductUrl } from './guidance-queries.js'

const scope = { memberId: 7, sessionEpoch: 2, storeId: 11 }
const conditions = { days: 7, purpose: 'OPERATING', prerequisite: 'UNKNOWN' }
const today = '2026-12-03'
const result = { source: 'DEMO', method: 'RULES', asOfDate: today, ...conditions, projection: { status: 'AVAILABLE', shortfall: 200000 }, candidates: [] }

test('서버 후보 조회는 기간·용도·조건과 취소 신호를 보내고 원본 결과를 유지한다', async () => {
  let call
  const api = createFinanceApi(async (path, options) => { call = { path, options }; return result })
  const client = new QueryClient()
  try {
    const response = await client.fetchQuery(financeGuidanceQueryOptions(api, scope, conditions, today))
    assert.deepEqual(response, result)
    assert.equal(call.path, '/stores/11/sales/finance-guidance?days=7&purpose=OPERATING&prerequisite=UNKNOWN')
    assert.ok(call.options.signal instanceof AbortSignal)
  } finally { client.clear() }
})

test('회원·세션·매장·조건·한국 기준일을 캐시에서 분리하고 미로그인은 호출하지 않는다', () => {
  const api = createFinanceApi(() => {})
  const original = financeGuidanceQueryOptions(api, scope, conditions, today)
  for (const other of [{ ...scope, memberId: 8 }, { ...scope, sessionEpoch: 3 }, { ...scope, storeId: 12 }]) assert.notDeepEqual(original.queryKey, financeGuidanceQueryOptions(api, other, conditions, today).queryKey)
  for (const next of [{ ...conditions, days: 30 }, { ...conditions, purpose: 'INTERIOR' }, { ...conditions, prerequisite: 'NOT_MET' }]) assert.notDeepEqual(original.queryKey, financeGuidanceQueryOptions(api, scope, next, today).queryKey)
  assert.notDeepEqual(original.queryKey, financeGuidanceQueryOptions(api, scope, conditions, '2026-12-04').queryKey)
  assert.equal(financeGuidanceQueryOptions(api, { ...scope, memberId: null }, conditions, today).enabled, false)
})

test('서버 실패·미확인 출처·다른 조건 응답을 데모 성공으로 바꾸지 않는다', async () => {
  const signal = new AbortController().signal
  const failed = createFinanceApi(async () => { throw new Error('조회 실패') })
  await assert.rejects(financeGuidanceQueryOptions(failed, scope, conditions, today).queryFn({ signal }), /조회 실패/)
  for (const wrong of [{ ...result, source: 'REAL' }, { ...result, days: 30 }, { ...result, projection: null }]) {
    const api = createFinanceApi(async () => wrong)
    await assert.rejects(financeGuidanceQueryOptions(api, scope, conditions, today).queryFn({ signal }), /확인할 수 없어요/)
  }
  assert.throws(() => failed.getFinanceGuidance(11, { days: 8 }), /기간/)
})

test('공식 상품 주소만 허용하고 외부 주소·스크립트·다른 상품 주소는 열지 않는다', () => {
  const good = { productId: 'P020006667', sourceUrl: 'https://spot.wooribank.com/pot/Dream?PRD_CD=P020006667' }
  assert.equal(financeProductUrl(good), good.sourceUrl)
  for (const sourceUrl of ['javascript:alert(1)', 'https://example.com', 'https://spot.wooribank.com.evil.com/pot/Dream?PRD_CD=P020006667', 'https://spot.wooribank.com/pot/Dream?PRD_CD=P020006795']) assert.equal(financeProductUrl({ ...good, sourceUrl }), null)
})

test('응답 기준일이 캐시 기준일과 다르면 전날·다음 날 자료를 저장하지 않는다', async () => {
  const client = new QueryClient()
  try {
    for (const asOfDate of ['2026-12-02', '2026-12-04']) {
      const api = createFinanceApi(async () => ({ ...result, asOfDate }))
      const options = financeGuidanceQueryOptions(api, scope, conditions, today)
      await assert.rejects(client.fetchQuery(options), /기준일이 달라요/)
      assert.equal(client.getQueryData(options.queryKey), undefined)
    }
  } finally { client.clear() }
})
