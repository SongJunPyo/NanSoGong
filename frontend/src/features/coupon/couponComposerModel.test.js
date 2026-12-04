import test from 'node:test'
import assert from 'node:assert/strict'
import { initialCouponDraft, couponDraftErrors, couponSendErrors, couponExpiry, couponRewardText, createCouponPreview, couponPreviewStatus, couponPreviewKey } from './couponComposerModel.js'

const now = new Date('2026-12-04T10:30:00+09:00')
const send = { audience: 'ALL', audienceNote: '', schedule: 'NOW', sendAt: '' }

test('쿠폰 입력 → 미리보기 → 발송 확인 기록 → 상태별 관리 흐름은 실제 쿠폰·발송 수치를 만들지 않는다', () => {
  const draft = initialCouponDraft()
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
  const record = createCouponPreview({ id: 'future', draft: initialCouponDraft(), send: later, now })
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
  const draft = initialCouponDraft()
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
