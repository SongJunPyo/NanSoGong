import test from 'node:test'
import assert from 'node:assert/strict'
import { createHomeLocalEventsApi } from './home-local.js'

const scope = { memberId: 1, sessionEpoch: 2, storeId: 7 }
const input = { title: ' 단체 주문 30잔 ', startDate: '2026-12-25', endDate: '2026-12-25', kind: '단체 주문', impact: '손님 많아짐' }

test('직접 등록→조회→화면 재진입과 매장/회원/세션 분리, 새로고침 초기화를 보존한다', async () => {
  const api = createHomeLocalEventsApi()
  await api.addLocalHomeEvent(scope, input)
  const data = await api.getLocalHomeEvents(scope)
  assert.equal(data[0].title, '단체 주문 30잔')
  assert.equal(data[0].type, 'CUSTOM')
  assert.match(data[0].description, /임시 보관/)
  for (const other of [{ ...scope, storeId: 8 }, { ...scope, memberId: 2 }, { ...scope, sessionEpoch: 3 }]) assert.deepEqual(await api.getLocalHomeEvents(other), [])
  data[0].title = '외부 수정'
  assert.equal((await api.getLocalHomeEvents(scope))[0].title, '단체 주문 30잔')
  assert.deepEqual(await createHomeLocalEventsApi().getLocalHomeEvents(scope), [])
})

test('잘못된 날짜와 빈 이름은 저장하지 않는다', async () => {
  const api = createHomeLocalEventsApi()
  await assert.rejects(api.addLocalHomeEvent(scope, { ...input, title: ' ' }), /일정 이름/)
  await assert.rejects(api.addLocalHomeEvent(scope, { ...input, startDate: '2026-02-30' }), /시작일/)
  await assert.rejects(api.addLocalHomeEvent(scope, { ...input, endDate: '2026-12-24' }), /시작일/)
  assert.deepEqual(await api.getLocalHomeEvents(scope), [])
})
