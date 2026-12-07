import test from 'node:test'
import assert from 'node:assert/strict'
import {
  ALT_REASON_TEXT, arrivalText, candidateView, checkoutStateText, editLines, jobFailText, jobView, queueSummary, skipText, startOutcome,
} from './suggestionModel.js'

const C1 = {
  candidateId: 'C1', supplierId: null, mallKey: 'saebyeok', productRef: 'B-3101', productName: '산토스 원두 1kg', optionId: null,
  sellerName: '차카타 커피', qty: 10, unitsPerOrder: '1000', unitPrice: 23800, shippingFee: 3000, expectedArrival: '2026-12-05',
  alternative: { reason: 'OUT_OF_STOCK', designatedProductRef: 'P-1001' }, lineAmount: '238000', totalAmount: '241000',
}
const C2 = { ...C1, candidateId: 'C2', supplierId: 3, mallKey: null, alternative: null, totalAmount: '247500', lineAmount: '245000', shippingFee: 2500 }

test('발주 신청 응답 → 다음 화면', () => {
  assert.deepEqual(startOutcome({ started: [{ itemId: 86, suggestionId: 9, job: null }], skipped: [] }, 86), { kind: 'suggestion', suggestionId: 9 })
  assert.deepEqual(startOutcome({ started: [{ itemId: 86, suggestionId: null, job: { jobId: 61 } }], skipped: [] }, 86), { kind: 'job', jobId: 61 })
  assert.deepEqual(
    startOutcome({ started: [], skipped: [{ itemId: 86, reason: 'NO_NEED', needReasons: ['COVERED_BY_INCOMING'] }] }, 86),
    { kind: 'skipped', reason: 'NO_NEED', needReasons: ['COVERED_BY_INCOMING'] },
  )
  assert.equal(startOutcome({ started: [], skipped: [] }, 86).kind, 'unknown')
})

test('건너뛴 사유 문구', () => {
  assert.match(skipText('NO_NEED', ['COVERED_BY_INCOMING']), /입고 예정/)
  assert.match(skipText('NO_NEED', ['NO_TARGET']), /목표 수량/)
  assert.match(skipText('NO_NEED', []), /주문할 양이 없어요/)
  assert.match(skipText('NO_SUPPLIER'), /주요 거래처/)
  assert.match(skipText('MANUAL_SUPPLIER'), /단골 가게/)
})

test('작업 진행 → 화면 상태', () => {
  assert.deepEqual(jobView({ status: 'RUNNING' }), { state: 'running' })
  assert.deepEqual(jobView({ status: 'SUCCEEDED', suggestionId: 9 }), { state: 'done', suggestionId: 9 })
  // 후보가 없으면 서버는 FAILED · GENERATION_FAILED 로 끝낸다 (contracts/purchase-suggest). 성공인데 제안이 없어도 멈추지 않게 실패로 본다
  assert.deepEqual(jobView({ status: 'SUCCEEDED', suggestionId: null }), { state: 'failed', errorCode: null })
  assert.deepEqual(jobView({ status: 'FAILED', errorCode: 'GENERATION_FAILED' }), { state: 'failed', errorCode: 'GENERATION_FAILED' })
  assert.equal(jobView({ status: 'FAILED', errorCode: 'TIMED_OUT' }).state, 'failed')
  assert.equal(jobView(undefined).state, 'running')
  assert.match(jobFailText('GENERATION_FAILED').title, /후보를 찾지 못했어요/)
  assert.match(jobFailText('TIMED_OUT').description, /오래 걸렸어요/)
  assert.match(jobFailText(null).title, /멈췄어요/)
})

test('후보 카드: 쇼핑몰 이름 · 금액 · 대안 사유', () => {
  const names = { suppliers: [{ id: 3, name: '한빛커피유통' }], malls: [{ mallKey: 'saebyeok', mallName: '새벽곳간' }] }
  const a = candidateView(C1, names)
  assert.equal(a.place, '새벽곳간')
  assert.equal(a.partner, true)
  assert.equal(a.total, 241000)
  assert.equal(a.line, 238000)
  assert.equal(a.altReason, ALT_REASON_TEXT.OUT_OF_STOCK)
  const b = candidateView(C2, names)
  assert.equal(b.place, '한빛커피유통')
  assert.equal(b.partner, false)
  assert.equal(b.altReason, null)
  assert.equal(candidateView({ ...C2, supplierId: 99 }, names).place, '거래처 99')
})

test('수량 고치기 본문: 바뀐 것이 없으면 null, 1 미만 · 정수 아님은 오류', () => {
  assert.equal(editLines([C1, C2], {}), null)
  assert.equal(editLines([C1, C2], { C1: 10 }), null)
  assert.deepEqual(editLines([C1, C2], { C1: 8 }), [{ candidateId: 'C1', qty: 8 }, { candidateId: 'C2', qty: 10 }])
  assert.throws(() => editLines([C1], { C1: 0 }), /1 이상/)
  assert.throws(() => editLines([C1], { C1: '' }), /1 이상/)
  assert.throws(() => editLines([C1], { C1: 1.5 }), /1 이상/)
})

test('주문 대기 요약', () => {
  assert.deepEqual(queueSummary([]), { malls: 0, lines: 0, total: 0 })
  assert.deepEqual(
    queueSummary([{ lines: [{}, {}], maxTotalAmount: '100' }, { lines: [{}], maxTotalAmount: 50 }]),
    { malls: 2, lines: 3, total: 150 },
  )
})

test('도착 예정일 문구', () => {
  assert.equal(arrivalText('2026-12-05'), '12월 5일 도착 예정')
  assert.equal(arrivalText(null), '도착일 미정')
})

test('주문서 상태 문구 (#408)', () => {
  assert.equal(checkoutStateText(null), null)
  assert.equal(checkoutStateText({ state: 'CREATING' }), '주문서를 만들고 있어요')
  assert.equal(checkoutStateText({ state: 'AWAITING_PAYMENT' }), '결제만 남았어요')
  assert.equal(checkoutStateText({ state: 'CHECKING_PAYMENT' }), '결제를 확인하고 있어요')
  assert.equal(checkoutStateText({ state: 'PAID' }), '결제 완료')
  assert.equal(checkoutStateText({ state: 'FAILED', message: '쇼핑몰 연결이 끊겼어요' }), '쇼핑몰 연결이 끊겼어요')
  assert.equal(checkoutStateText({ state: 'FAILED', message: null }), '주문서를 만들지 못했어요')
})
