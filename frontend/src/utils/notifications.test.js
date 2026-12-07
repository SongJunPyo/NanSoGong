import test from 'node:test'
import assert from 'node:assert/strict'
import {
  failedDecisionIds, loadNotificationState, notificationLink, pruneNotificationSources, pruneNotificationState, saveNotificationState, toNotification, weeklyProgress,
} from './notifications.js'

const weekly = {
  suggestionId: 107, suggestionType: 'STOCK_ALERT', urgency: 'NORMAL', workflowKey: 'STOCK_COUNT:2026-11-30',
  title: '이번 주 재고 정비할 시간이에요', summary: '확인할 품목 7개 중 먼저 볼 3개를 골랐어요', createdAt: '2026-11-30T00:00:00Z',
  payload: { kind: 'WEEKLY_COUNT', weekStart: '2026-11-30', candidateCount: 7, items: [
    { itemId: 12, itemName: '원두', reason: 'CHECK_NEEDED' },
    { itemId: 11, itemName: '우유', reason: 'SHORTAGE' },
    { itemId: 2, itemName: '컵', reason: 'NOT_COUNTED' },
  ] },
}

test('주간 정비 알림: 알림 뒤에 실사한 품목만 확인으로 세고, 다음 셀 품목의 실사 화면으로 간다', () => {
  const stocks = [
    { itemId: 12, baseType: 'COUNT', baseAt: '2026-11-30T03:00:00Z' },     // 알림 뒤 실사
    { itemId: 11, baseType: 'COUNT', baseAt: '2026-11-29T23:00:00Z' },     // 알림 전 실사
    { itemId: 2, baseType: 'INITIAL', baseAt: '2026-12-01T00:00:00Z' },    // 초기 재고는 실사가 아니다
  ]
  const progress = weeklyProgress(weekly, stocks)
  assert.deepEqual(progress.items.map((item) => item.done), [true, false, false])
  assert.equal(progress.done, 1)

  const row = toNotification(weekly, { readIds: [107], stocks })
  assert.equal(row.severity, 'normal')
  assert.equal(row.description, '원두 · 우유 · 컵 외 4개 · 3개 중 1개 확인')
  assert.equal(row.to, '/inventory/adjust?item=11')
  assert.equal(row.read, true)
})

test('주간 정비 알림: 다 셌으면 재고 화면으로 · 셀 품목이 없으면 서버 요약', () => {
  const all = [12, 11, 2].map((itemId) => ({ itemId, baseType: 'COUNT', baseAt: '2026-12-01T00:00:00Z' }))
  const done = toNotification(weekly, { stocks: all })
  assert.equal(done.description, '원두 · 우유 · 컵 외 4개 · 3개 모두 확인했어요')
  assert.equal(done.to, '/inventory')

  // 재고에 없는 품목(사용 중지 등)은 셌다고 보지 않는다
  assert.equal(toNotification(weekly, { stocks: [] }).description, '원두 · 우유 · 컵 외 4개 · 3개 중 0개 확인')

  const empty = { ...weekly, summary: '꼭 확인할 품목은 없어요', payload: { kind: 'WEEKLY_COUNT', items: [], candidateCount: 0 } }
  assert.equal(toNotification(empty).description, '꼭 확인할 품목은 없어요')
  assert.equal(toNotification(empty).to, '/inventory')
})

test('재고 부족 알림은 품목 상세로, 다른 제안은 각 화면으로, 긴급도는 패널 중요도로', () => {
  const stock = { suggestionId: 113, suggestionType: 'STOCK_ALERT', urgency: 'URGENT', title: '우유 재고 부족', summary: '추정 재고 20,072ml',
    createdAt: '2026-12-01T15:05:00Z', payload: { itemId: 11, itemName: '우유' } }
  assert.deepEqual(toNotification(stock), {
    id: 113, severity: 'urgent', title: '우유 재고 부족 · 도착 전에 떨어져요', description: '추정 재고 20,072ml', createdAt: '2026-12-01T15:05:00Z',
    to: '/inventory/items/11', read: false, stockAlert: true,
  })
  assert.equal(notificationLink({ suggestionType: 'PURCHASE' }), '/orders/recommendation')
  assert.equal(notificationLink({ suggestionType: 'COUPON' }), '/promotions')
  assert.equal(notificationLink({ suggestionType: 'MENU' }), '/menu/recommendations')
  assert.equal(notificationLink({ suggestionType: 'DATA_FIX' }), '/settings/integrations/pos-menus')
  assert.equal(notificationLink({ suggestionType: 'STOCK_ALERT', payload: {} }), '/inventory')
  assert.equal(toNotification({ ...stock, urgency: 'WARNING', summary: null }).severity, 'warning')
  // 같은 '재고 부족'이라도 색(긴급도)의 이유를 제목에 붙인다 (#567). 재고 없음 · 주간 정비 · 다른 제안은 그대로
  assert.equal(toNotification({ ...stock, urgency: 'WARNING' }).title, '우유 재고 부족 · 주문할 때예요')
  assert.equal(toNotification({ ...stock, title: '우유 재고 없음' }).title, '우유 재고 없음')
  assert.equal(toNotification({ ...stock, suggestionType: 'PURCHASE' }).title, '우유 재고 부족')
  assert.equal(toNotification({ ...stock, urgency: 'NORMAL', payload: { kind: 'WEEKLY_COUNT' }, title: '이번 주 재고 정비할 시간이에요' }).title, '이번 주 재고 정비할 시간이에요')
  assert.equal(toNotification({ ...stock, summary: null }).description, '')
  assert.equal(toNotification({ ...stock, suggestionType: 'PURCHASE' }).stockAlert, false)
})

test('읽음 · 지움 저장: 깨진 값 · 저장 차단에도 빈 상태로 돈다, 목록에서 사라진 번호는 버린다', () => {
  const memory = new Map()
  const storage = { getItem: (key) => memory.get(key) ?? null, setItem: (key, value) => memory.set(key, value) }
  saveNotificationState(storage, 'k', { read: [1, 2], hidden: [3] })
  assert.deepEqual(loadNotificationState(storage, 'k'), { read: [1, 2], hidden: [3] })

  memory.set('broken', '{not json')
  assert.deepEqual(loadNotificationState(storage, 'broken'), { read: [], hidden: [] })
  memory.set('odd', JSON.stringify({ read: ['x', 4], hidden: 'y' }))
  assert.deepEqual(loadNotificationState(storage, 'odd'), { read: [4], hidden: [] })

  const blocked = { getItem: () => { throw new Error('blocked') }, setItem: () => { throw new Error('blocked') } }
  assert.deepEqual(loadNotificationState(blocked, 'k'), { read: [], hidden: [] })
  assert.doesNotThrow(() => saveNotificationState(blocked, 'k', { read: [1], hidden: [] }))
  assert.deepEqual(loadNotificationState(undefined, 'k'), { read: [], hidden: [] })

  assert.deepEqual(pruneNotificationState({ read: [1, 2], hidden: [3] }, [2, 3]), { read: [2], hidden: [3] })
  assert.deepEqual(pruneNotificationState({ read: [1], hidden: [] }, null), { read: [1], hidden: [] })
})

test('주간 정비 알림: 재고를 못 받았으면(조회 중 · 실패) "0개 확인"으로 보이지 않고 실사 화면에서 직접 고르게 한다', () => {
  const loading = toNotification(weekly)
  assert.equal(loading.description, '원두 · 우유 · 컵 외 4개 · 확인 상태를 불러오는 중이에요')
  assert.equal(loading.to, '/inventory/adjust')
  assert.equal(weeklyProgress(weekly, null).known, false)
  assert.equal(weeklyProgress(weekly, null).done, null)

  const failed = toNotification(weekly, { stocks: null, stocksError: true })
  assert.equal(failed.description, '원두 · 우유 · 컵 외 4개 · 확인 상태를 불러오지 못했어요')
  assert.equal(failed.to, '/inventory/adjust')
})



test('주간 매출 알림 버전은 제안 번호와 충돌하지 않고 저장·다시 읽기·새 버전 정리를 지원한다', () => {
  let saved
  const storage = { setItem: (_key, value) => { saved = value }, getItem: () => saved }
  saveNotificationState(storage, 'member-store', { read: [7, 'weekly-sales:7'], hidden: ['weekly-sales:7'] })
  const state = loadNotificationState(storage, 'member-store')
  assert.deepEqual(state, { read: [7, 'weekly-sales:7'], hidden: ['weekly-sales:7'] })
  assert.deepEqual(pruneNotificationState(state, [7, 'weekly-sales:8']), { read: [7], hidden: [] })
  assert.deepEqual(pruneNotificationState(state, null), state)
})


test('재고 알림 확인 결과: 서버가 받지 못한 것만 다시 보이고, 409 · 404 는 이미 처리된 것으로 본다', () => {
  const fail = (status) => ({ status: 'rejected', reason: Object.assign(new Error('x'), { status }) })
  const ok = { status: 'fulfilled', value: {} }
  assert.deepEqual(failedDecisionIds([1, 2, 3, 4, 5], [ok, fail(409), fail(404), fail(500), fail(undefined)]), [4, 5])
  assert.deepEqual(failedDecisionIds([], []), [])

})


test('주간 조회 실패 중에도 기존 알림 기록을 정리하고 주간 읽음 기록은 보존한다', () => {
  const state = { read: [1, 9, 'weekly-sales:7'], hidden: [9, 'weekly-sales:7'] }
  assert.deepEqual(pruneNotificationSources(state, [1], null), {
    read: [1, 'weekly-sales:7'], hidden: ['weekly-sales:7'],
  })
  // 주간 조회가 복구되어 새 버전이 확인되면 이전 주간 기록만 정리한다.
  assert.deepEqual(pruneNotificationSources(state, null, ['weekly-sales:8']), { read: [1, 9], hidden: [9] })
  assert.deepEqual(pruneNotificationSources(state, [1], ['weekly-sales:8']), { read: [1], hidden: [] })
  assert.deepEqual(pruneNotificationSources(state, null, null), state)
})
