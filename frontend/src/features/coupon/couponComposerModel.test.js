import test from 'node:test'
import assert from 'node:assert/strict'
import { initialCouponDraft, couponDraftErrors, couponSendErrors, couponExpiry, couponRewardText, createCouponPreview, couponPreviewStatus, couponPreviewKey, updateCouponPreview, cancelCouponPreview, couponDraftFromCondition } from './couponComposerModel.js'

const now = new Date('2026-12-04T10:30:00+09:00')
const send = { audience: 'ALL', audienceNote: '', schedule: 'NOW', sendAt: '' }
// 처음 초안은 이름이 비어 있다 (회색 예시 문구만). 사장님이 이름을 적은 초안
const namedDraft = () => ({ ...initialCouponDraft(), title: '주말 아메리카노 할인' })

test('쿠폰 입력 → 미리보기 → 발송 확인 기록 → 상태별 관리 흐름은 실제 쿠폰·발송 수치를 만들지 않는다', () => {
  const draft = namedDraft()
  assert.deepEqual(couponDraftErrors(draft), {})
  assert.equal(couponRewardText(draft), '총 주문 금액 10% 할인')
  const record = createCouponPreview({ id: 'flow', draft, send, now, storeName: '모닝컵', menuNames: [] })
  assert.equal(record.screenPreview, true)
  assert.equal(record.validFrom, '2026-12-04')
  assert.equal(record.validTo, '2027-01-02')
  assert.equal(couponPreviewStatus(record, now), 'RUNNING')
  assert.equal(couponPreviewStatus(record, new Date('2027-01-03T00:00:00+09:00')), 'ENDED')
  for (const key of ['couponId', 'usage', 'customerCount', 'sendCost', 'posSyncStatus']) assert.ok(!(key in record))
  draft.menuIds.push(7)
  assert.deepEqual(record.draft.menuIds, [])
})

test('한국 시간으로 미래 예약을 검증하고 월·연도 경계의 유효기간을 포함해 계산한다', () => {
  const later = { ...send, schedule: 'LATER', sendAt: '2026-12-31T23:00' }
  const record = createCouponPreview({ id: 'future', draft: namedDraft(), send: later, now })
  assert.equal(record.validTo, '2027-01-29')
  assert.equal(couponPreviewStatus(record, now), 'UPCOMING')
  assert.equal(couponExpiry('2028-02-28', 7), '2028-03-05')
  assert.equal(couponExpiry('2026-12-04', 1), '2026-12-04')
  assert.ok(couponSendErrors({ ...later, sendAt: '2026-12-04T09:00' }, now).sendAt)
  assert.ok(couponSendErrors({ ...later, sendAt: '2026-02-31T09:00' }, now).sendAt)
  assert.ok(couponSendErrors({ ...later, sendAt: '' }, now).sendAt)
  assert.ok(couponSendErrors({ ...send, audience: 'SOME', audienceNote: '' }, now).audienceNote)
})

test('제목·내용·할인·상품·버튼 주소의 잘못된 입력을 발송 확인 전에 차단한다', () => {
  assert.equal(initialCouponDraft().title, '')                     // 기본 이름은 값이 아니라 회색 예시 문구
  assert.ok(couponDraftErrors(initialCouponDraft()).title)          // 이름을 적지 않으면 막는다
  const draft = namedDraft()
  for (const [field, value] of [['title', ''], ['content', ''], ['discountValue', '100'], ['minimumOrder', '-1'], ['buttonUrl', 'javascript:alert(1)']]) assert.ok(couponDraftErrors({ ...draft, [field]: value })[field], field)
  assert.ok(couponDraftErrors({ ...draft, title: '가'.repeat(21) }).title)
  assert.ok(couponDraftErrors({ ...draft, content: '가'.repeat(201) }).content)
  assert.ok(couponDraftErrors({ ...draft, scope: 'MENU', menuIds: [] }).menuIds)
  assert.ok(couponDraftErrors({ ...draft, reward: 'GIFT', giftName: '' }).giftName)
  assert.deepEqual(couponDraftErrors({ ...draft, reward: 'GIFT', giftName: '아메리카노 1잔' }), {})
  assert.throws(() => createCouponPreview({ id: 'bad', draft: { ...draft, title: '' }, send, now }))
})

test('화면 시연 기록은 회원·세션·매장별 실제 조회 캐시와 분리한다', () => {
  const scope = { memberId: 1, sessionEpoch: 3, storeId: 2 }
  const key = couponPreviewKey(scope)
  assert.notDeepEqual(key, couponPreviewKey({ ...scope, storeId: 4 }))
  assert.notDeepEqual(key, couponPreviewKey({ ...scope, memberId: 4 }))
  assert.notDeepEqual(key, couponPreviewKey({ ...scope, sessionEpoch: 4 }))
  assert.equal(key[1], 'screen-preview')
})

test('시연 생성 → 수정 → 취소는 원 발송 시점과 이력을 보존하고 취소 뒤 수정·재발송을 막는다', () => {
  const record = createCouponPreview({ id: 'editable', draft: namedDraft(), send, now, menuNames: [] })
  const edited = updateCouponPreview(record, { draft: { ...record.draft, title: '할인 변경', discountValue: '15', validDays: 14 }, menuNames: [], now: new Date('2026-12-05T12:00:00+09:00') })
  assert.equal(edited.sendAt, record.sendAt)
  assert.equal(edited.createdAt, record.createdAt)
  assert.equal(edited.validFrom, '2026-12-04')
  assert.equal(edited.validTo, '2026-12-17')
  assert.equal(edited.draft.discountValue, '15')
  assert.equal(record.draft.discountValue, '10')
  const cancelled = cancelCouponPreview(edited, now)
  assert.equal(couponPreviewStatus(cancelled, now), 'CANCELLED')
  assert.deepEqual(cancelled.draft, edited.draft)
  assert.equal(cancelCouponPreview(cancelled), cancelled)
  assert.throws(() => updateCouponPreview(cancelled, { draft: edited.draft, menuNames: [], now }), /취소된/)
})

test('예약 시연 수정은 예약 시각을 유지하며 이미 지난 유효기간·잘못된 할인으로 바꾸지 않는다', () => {
  const draft = namedDraft()
  const record = createCouponPreview({ id: 'later-edit', draft, send: { ...send, schedule: 'LATER', sendAt: '2026-12-31T10:00' }, now, menuNames: [] })
  const edited = updateCouponPreview(record, { draft: { ...draft, discountValue: '20' }, menuNames: [], now })
  assert.equal(edited.sendAt, '2026-12-31T10:00:00+09:00')
  assert.equal(couponPreviewStatus(edited, now), 'UPCOMING')
  assert.throws(() => updateCouponPreview(record, { draft: { ...draft, discountValue: '100' }, menuNames: [], now }), /입력/)
  const active = createCouponPreview({ id: 'short', draft, send, now, menuNames: [] })
  assert.throws(() => updateCouponPreview(active, { draft: { ...draft, validDays: 1 }, menuNames: [], now: new Date('2026-12-05T10:00:00+09:00') }), /유효기간/)
  assert.throws(() => cancelCouponPreview(active, new Date('2027-02-01T10:00:00+09:00')), /기간이 끝난/)
})


test('조건 폼의 직접 지정 기간·시간을 시연 생성과 수정에 보존하고 기간 이후 발송을 막는다', () => {
  const condition = { name: '15시 커피 할인', menuIds: [1], discountType: 'AMOUNT', discountValue: 1000, validFrom: '2026-12-10', validTo: '2026-12-21', timeRanges: [{ start: '15:00', end: '17:00' }], daysOfWeek: ['MON'], issueQty: 50, usageLimitQty: null, goal: null, reason: '' }
  const draft = couponDraftFromCondition(condition)
  const record = createCouponPreview({ id: 'condition', draft, send, now, menuNames: ['커피'] })
  assert.equal(record.validFrom, condition.validFrom)
  assert.equal(record.validTo, condition.validTo)
  assert.deepEqual(record.draft.condition.timeRanges, condition.timeRanges)
  assert.equal(couponPreviewStatus(record, now), 'UPCOMING')
  const changed = couponDraftFromCondition({ ...condition, name: '16시 커피 할인', validTo: '2026-12-25', timeRanges: [{ start: '16:00', end: '18:00' }] }, draft)
  const updated = updateCouponPreview(record, { draft: changed, menuNames: ['커피'], now })
  assert.equal(updated.validFrom, record.validFrom)
  assert.equal(updated.validTo, '2026-12-25')
  assert.equal(updated.sendAt, record.sendAt)
  assert.throws(() => createCouponPreview({ id: 'late', draft, send: { ...send, schedule: 'LATER', sendAt: '2026-12-22T10:00' }, now }), /발송일/)
})
