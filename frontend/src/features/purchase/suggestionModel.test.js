import test from 'node:test'
import assert from 'node:assert/strict'
import {
  ALT_REASON_TEXT, arrivalText, autoAlternativeNotice, canSearchAlternatives, candidateView, checkoutStateText, editLines, isManualCandidate, jobFailText, jobView, manualApproveText, manualLines,
  manualResultBody, manualResultOverdue, manualResultTotal, manualSmsText, openSuggestionByItem, isListedOrder, orderView, queueSummary, queuedCompanions, canReceive, batchPath, parseBatch, batchRow, batchPlan, batchItemName, batchClosedText, readBatchPicks, saveBatchPick, pickedCandidate, batchChecked, BATCH_PICKS_KEY, readBatchAltJobs, saveBatchAltJob, forgetBatchItems, batchResultNotice, firstOrderTab, BATCH_ALT_JOBS_KEY, receivableLines, canCancel, canCloseLine, skipText, smsHref, startOutcome,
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

test('열린 추천을 품목 번호로 찾는다 (#584): 품목 번호가 없는 제안은 빼고, 겹치면 앞 것', () => {
  const map = openSuggestionByItem([
    { suggestionId: 12, payload: { itemId: 86 } },
    { suggestionId: 10, payload: { itemId: 86 } },
    { suggestionId: 11, payload: { itemId: '87' } },
    { suggestionId: 13, payload: null },
  ])
  assert.equal(map.get(86), 12)
  assert.equal(map.get(87), 11)
  assert.equal(map.size, 2)
  assert.equal(openSuggestionByItem(undefined).size, 0)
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
  // 대안 추천 받기: 못 찾아도 주 거래처 추천은 남는다
  assert.equal(jobFailText('GENERATION_FAILED', { alternatives: true }).title, '대신 살 다른 상품을 찾지 못했어요')
  assert.equal(jobFailText('TIMED_OUT', { alternatives: true }).title, '대신 살 곳을 찾다가 멈췄어요')
  assert.match(jobFailText('TIMED_OUT', { alternatives: true }).description, /^주 거래처 추천은 그대로 있어요\./)
  assert.doesNotMatch(jobFailText('GENERATION_FAILED', { alternatives: true }).description, /단골 가게/)
  // 다시 추천받기 실패: [발주 추천 받기]는 같은 옛 추천을 주므로 원래 추천으로 돌려보낸다
  assert.equal(jobFailText('GENERATION_FAILED', { regenerated: true }).title, '새로 살 수 있는 후보를 찾지 못했어요')
  assert.match(jobFailText('TIMED_OUT', { regenerated: true }).description, /^원래 추천은 그대로 있어요\./)
  // 조회 중단은 원인별로: 로그인 필요는 다시 연결 버튼, 조회 오류는 잠시 뒤 다시 (못 찾았다고 하지 않는다)
  assert.equal(jobFailText('MALL_AUTH_REQUIRED').reconnect, true)
  assert.match(jobFailText('MALL_AUTH_REQUIRED', { alternatives: true }).description, /^주 거래처 추천은 그대로 있어요\. 쇼핑몰 연결 화면에서 \[다시 연결\]/)
  assert.match(jobFailText('MALL_AUTH_REQUIRED', { regenerated: true }).description, /^원래 추천은 그대로 있어요\./)
  assert.equal(jobFailText('LOOKUP_FAILED', { alternatives: true }).title, '쇼핑몰 상품을 불러오지 못해 멈췄어요')
  assert.equal(jobFailText('LOOKUP_FAILED').reconnect, undefined)
  for (const code of ['MALL_AUTH_REQUIRED', 'LOOKUP_FAILED']) assert.doesNotMatch(jobFailText(code).title, /찾지 못했어요/)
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
  assert.deepEqual(queueSummary([]), { malls: 0, lines: 0, total: 0, unpriced: 0, overdue: 0 })
  assert.deepEqual(
    queueSummary([{ lines: [{}, {}], maxTotalAmount: '100' }, { lines: [{}], maxTotalAmount: 50 }]),
    { malls: 2, lines: 3, total: 150, unpriced: 0, overdue: 0 },
  )
})

test('주문 대기 요약: 단가 미정인 단골 가게 대기는 0원으로 세지 않고 확인된 금액만 더한다 (#423)', () => {
  assert.deepEqual(
    queueSummary([{ lines: [{}], maxTotalAmount: 100 }, { lines: [{}, {}], maxTotalAmount: null, pricedAmount: '30' }]),
    { malls: 2, lines: 3, total: 130, unpriced: 1, overdue: 0 },
  )
})

test('단골 가게 결과 미입력: 주문 대기를 만든 지 24시간이 지나면 (#423)', () => {
  const now = Date.parse('2026-12-08T12:00:00+09:00')
  const manual = (createdAt) => ({ orderMethod: 'MANUAL', createdAt, lines: [{}], maxTotalAmount: 100 })
  assert.equal(manualResultOverdue(manual('2026-12-07T12:00:00+09:00'), now), true) // 딱 24시간
  assert.equal(manualResultOverdue(manual('2026-12-07T12:00:01+09:00'), now), false)
  assert.equal(manualResultOverdue({ ...manual('2026-12-01T00:00:00Z'), orderMethod: 'BROWSER' }, now), false) // 쇼핑몰은 보지 않는다
  assert.equal(manualResultOverdue(manual(null), now), false)
  assert.equal(queueSummary([manual('2026-12-06T09:00:00Z'), manual('2026-12-08T02:00:00Z')], now).overdue, 1)
})

test('대안 추천 받기는 결정 전 주 거래처 추천(단골 가게 줄 · 지정 상품)에 대안이 없을 때만', () => {
  const manualLine = { candidateId: 'C1', supplierId: 7, productRef: null, qty: 3 }
  const designatedLine = { ...C2, candidateId: 'C1', productRef: 'P-1001' }
  const ownerRequested = { ...C1, candidateId: 'C2', alternative: { reason: 'OWNER_REQUESTED', designatedProductRef: 'P-1001' } }
  const suggestion = (status, candidates, outcome = 'MANUAL_SUPPLIER') => ({ status, payload: { designated: { outcome }, candidates } })
  assert.equal(canSearchAlternatives(suggestion('PENDING', [manualLine])), true)
  assert.equal(canSearchAlternatives(suggestion('ON_HOLD', [manualLine])), true)
  assert.equal(canSearchAlternatives(suggestion('APPROVED', [manualLine])), false)
  assert.equal(canSearchAlternatives(suggestion('PENDING', [C1, { ...manualLine, candidateId: 'C2' }])), false) // 이미 찾은 버전
  assert.equal(canSearchAlternatives(suggestion('PENDING', [designatedLine], 'OK')), true) // 쇼핑몰 주 거래처 지정 상품
  assert.equal(canSearchAlternatives(suggestion('PENDING', [designatedLine, ownerRequested], 'OK')), false) // 이미 찾은 버전
  assert.equal(canSearchAlternatives(suggestion('PENDING', [C1], 'OUT_OF_STOCK')), false) // 자동 대안 제안
  assert.equal(canSearchAlternatives(suggestion('PENDING', [], 'OK')), false)
  assert.equal(canSearchAlternatives(null), false)
})

test('자동 대안 제안이면 설정한 상품에 무슨 일이 있었는지 알린다', () => {
  const check = { productName: '하우스 블렌드 원두 1kg', price: 31000, inStock: false, expectedArrival: '2026-12-12', checkedAt: '2026-12-09T10:00:00+09:00' }
  const auto = (outcome, designatedCheck, extra = {}) => ({
    status: 'PENDING', evidence: designatedCheck ? { designatedCheck } : {}, ...extra,
    payload: { designated: { supplierId: 3, productRef: 'P-1001', outcome }, candidates: [{ ...C1, alternative: { reason: outcome, designatedProductRef: 'P-1001' } }] },
  })
  const soldOut = autoAlternativeNotice(auto('OUT_OF_STOCK', check)).text
  assert.match(soldOut, /'하우스 블렌드 원두 1kg'/)
  assert.match(soldOut, /품절/)
  assert.match(soldOut, /그래서 AI가 다른 상품을 대안으로 찾았어요/)
  assert.match(soldOut, /이미 대안을 찾아 드려서 \[대안 추천 받기\]는 보이지 않아요\.$/)
  assert.match(autoAlternativeNotice(auto('OUT_OF_STOCK', null)).text, /설정한 상품/)
  assert.match(autoAlternativeNotice(auto('PRICE_LIMIT_EXCEEDED', check)).text, /31,000원으로 가격 기준을 넘었어요/)
  assert.match(autoAlternativeNotice(auto('ARRIVAL_TOO_LATE', check)).text, /12월 12일에 와서 필요한 날보다 늦어요/)
  assert.match(autoAlternativeNotice(auto('PRODUCT_NOT_FOUND', null)).text, /품목 수정에서 상품을 다시 골라 주세요/)
  const none = { ...auto('NO_DESIGNATED_PRODUCT', null), payload: { designated: { supplierId: 3, productRef: null, outcome: 'NO_DESIGNATED_PRODUCT' }, candidates: [{ ...C1, alternative: { reason: 'NO_DESIGNATED_PRODUCT', designatedProductRef: null } }] } }
  // 후보가 주 거래처가 아닌 쇼핑몰일 수 있어 쇼핑몰 이름을 쓰지 않는다
  assert.match(autoAlternativeNotice(none).text, /^설정한 상품이 없어 AI가 찾은 상품이에요\./)
  assert.equal(autoAlternativeNotice({ status: 'PENDING', payload: { designated: { outcome: 'OK' }, candidates: [C2] } }), null)
  assert.equal(autoAlternativeNotice(null), null)
})

test('사장님이 요청한 대안은 그 사유로 보인다', () => {
  const view = candidateView({ ...C1, alternative: { reason: 'OWNER_REQUESTED', designatedProductRef: 'P-1001' } })
  assert.equal(view.altReason, '사장님이 요청해 찾은 대안이에요')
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

// ---- 단골 가게 (#423) ----

const MANUAL = {
  candidateId: 'C1', supplierId: 7, mallKey: null, productRef: null, productName: '우유', optionId: null, optionName: null, sellerName: null,
  qty: 96, unitsPerOrder: '1000', unitPrice: null, shippingFee: null, expectedArrival: '2026-12-09', checkedAt: null, alternative: null,
  lineAmount: null, totalAmount: null,
}

test('단골 가게 줄: 상품 코드가 없으면 단골 가게 줄이고, 금액이 없으면 null 로 둔다 (0원을 만들지 않는다)', () => {
  const view = candidateView(MANUAL, { suppliers: [{ id: 7, name: '동네우유상회', contact: '010-1234-5678' }] })
  assert.equal(isManualCandidate(MANUAL), true)
  assert.equal(isManualCandidate(C1), false)
  assert.equal(view.manual, true)
  assert.equal(view.contact, '010-1234-5678')
  assert.equal(view.total, null)
  assert.equal(view.shippingFee, null)
  assert.equal(manualApproveText(view), '승인하고 동네우유상회에 연락하기')
  assert.equal(manualApproveText({ ...view, total: 249600 }), '승인하고 동네우유상회에 연락하기 · 예상 249,600원')
})

test('연락 줄: 발주 상세 · 주문 대기 모양을 같은 줄로 바꾸고 끝난 줄은 뺀다', () => {
  const fromOrder = manualLines({ lines: [
    { id: 31, itemName: '우유', quantity: '96.000', purchaseUnit: '팩', unitPrice: null, lineStatus: 'ORDERED' },
    { id: 32, itemName: '원두', quantity: '2', purchaseUnit: '봉', unitPrice: '22000', lineStatus: 'CLOSED_REMAINING' },
  ] })
  assert.deepEqual(fromOrder, [{ lineId: 31, itemName: '우유', qty: 96, purchaseUnit: '팩', unitPrice: null }])
  const fromQueue = manualLines({ lines: [{ lineId: 31, itemName: '우유', qty: 96, purchaseUnit: null, unitPrice: 2600 }] })
  assert.deepEqual(fromQueue, [{ lineId: 31, itemName: '우유', qty: 96, purchaseUnit: '개', unitPrice: 2600 }])
})

test('문자 본문 · 주소: 품목 · 수량만, 번호는 숫자만', () => {
  const body = manualSmsText([{ itemName: '우유', qty: 96, purchaseUnit: '팩' }, { itemName: '생크림', qty: 1200, purchaseUnit: '팩' }])
  assert.equal(body, '안녕하세요. 주문 부탁드립니다.\n- 우유 96팩\n- 생크림 1,200팩')
  assert.equal(smsHref('010-1234-5678', '주문'), 'sms:01012345678?&body=%EC%A3%BC%EB%AC%B8')
})

test('결과 입력 본문: 고치지 않은 줄은 승인 수량 · 예상 단가, 0 은 주문 안 함', () => {
  const lines = [{ lineId: 31, itemName: '우유', qty: 96, purchaseUnit: '팩', unitPrice: null }, { lineId: 32, itemName: '원두', qty: 2, purchaseUnit: '봉', unitPrice: 22000 }]
  const body = manualResultBody(lines, { 31: { qty: 80, unitPrice: 2600 }, 32: { qty: 0 } }, 3000)
  assert.deepEqual(body, { items: [{ purchaseOrderItemId: 31, qty: 80, unitPrice: 2600 }, { purchaseOrderItemId: 32, qty: 0, unitPrice: null }], shippingFee: 3000 })
  assert.equal(manualResultTotal(lines, { 31: { qty: 80, unitPrice: 2600 }, 32: { qty: 0 } }, 3000), 211000)
  assert.deepEqual(manualResultBody(lines, { 31: { unitPrice: 2600 } }, '').items[1], { purchaseOrderItemId: 32, qty: 2, unitPrice: 22000 })
})

test('결과 입력 본문: 단가 없음 · 모두 0 · 음수 수량은 막는다', () => {
  const lines = [{ lineId: 31, itemName: '우유', qty: 96, purchaseUnit: '팩', unitPrice: null }]
  assert.throws(() => manualResultBody(lines, {}, ''), /우유 단가/)
  assert.throws(() => manualResultBody(lines, { 31: { qty: 0 } }, ''), /주문한 품목이 없어요/)
  assert.throws(() => manualResultBody(lines, { 31: { qty: -1, unitPrice: 1 } }, ''), /0 이상 정수/)
  assert.equal(manualResultTotal(lines, {}, ''), null)
})

test('발주 현황 카드: 주문서 상태로 만드는 중 · 결제 대기 · 결제 확인 중을 나눈다', () => {
  const row = { id: 2344, supplierName: '새벽곳간', orderMethod: 'BROWSER', status: 'REQUESTED', paymentStatus: 'PENDING', checkoutState: 'AWAITING_PAYMENT',
    sendStatus: null, totalAmount: '45000.00', orderedAt: '2026-12-08T03:43:00Z', expectedArrival: '2026-12-10', createdAt: '2026-12-08T03:40:00Z' }
  assert.deepEqual(orderView(row), {
    id: 2344, group: 'progress', status: '결제 대기', tone: 'amber', title: '새벽곳간 발주',
    sub: '12.8 주문 · 45,000원 · 12월 10일 도착 예정', to: '/orders/checkout?order=2344',
  })
  assert.deepEqual([orderView({ ...row, checkoutState: 'CREATING' }).status, orderView({ ...row, checkoutState: 'CHECKING_PAYMENT' }).status], ['주문서 만드는 중', '결제 확인 중'])
  assert.equal(orderView({ ...row, checkoutState: 'CREATING' }).to, '/orders/checkout?order=2344')
  // 결제가 끝났거나 주문서 상태를 모르면 발주 상태 그대로 (결제 화면에 연결하지 않는다)
  assert.deepEqual(orderView({ ...row, paymentStatus: 'PAID', checkoutState: 'PAID' }), { ...orderView(row), status: '주문 완료', tone: 'blue', to: '/orders/2344' })
  assert.equal(orderView({ ...row, checkoutState: null }).status, '주문 완료')
  // 단골 가게 직접 주문은 결제 상태를 몰라도(UNKNOWN) 주문 완료
  assert.equal(orderView({ ...row, orderMethod: 'MANUAL', paymentStatus: 'UNKNOWN', checkoutState: null }).status, '주문 완료')
})

test('발주 현황 카드: API 거래처 보내기 · 완료 · 실패 탭', () => {
  const api = { id: 7, supplierName: '한빛유통', orderMethod: 'API', status: 'READY_TO_SEND', paymentStatus: 'PENDING', checkoutState: null,
    sendStatus: 'PENDING', totalAmount: '12000', orderedAt: null, expectedArrival: null, createdAt: '2026-12-08T01:00:00Z' }
  assert.deepEqual([orderView(api).group, orderView(api).status], ['progress', '보내는 중'])
  assert.deepEqual([orderView({ ...api, sendStatus: 'FAILED' }).group, orderView({ ...api, sendStatus: 'FAILED' }).status], ['issue', '전송 실패'])
  assert.equal(orderView({ ...api, sendStatus: 'FAILED' }).to, '/orders/7') // 결제 화면이 아닌 카드는 발주 상세로
  const done = orderView({ ...api, status: 'RECEIVED', paymentStatus: 'PAID', sendStatus: null })
  assert.equal(done.group, 'done')
  assert.equal(done.sub, '12.8 주문 · 12,000원') // 끝난 발주는 도착 예정을 붙이지 않는다
  assert.equal(orderView({ ...api, status: 'NEEDS_CHECK' }).group, 'issue')
  assert.deepEqual([orderView({ ...api, orderMethod: 'BROWSER', status: 'REQUESTED', paymentStatus: 'FAILED' }).status, orderView({ ...api, orderMethod: 'BROWSER', status: 'REQUESTED', paymentStatus: 'FAILED' }).to], ['결제 실패', '/orders/checkout?order=7'])
  // 금액 · 주문 시각이 없으면 그 칸을 빼고, 모르는 상태는 확인 필요로
  assert.equal(orderView({ ...api, totalAmount: null, createdAt: null }).sub, '도착일 미정')
  assert.equal(orderView({ ...api, status: 'SOMETHING_NEW' }).group, 'issue')
})

test('발주 현황 목록: 주문 대기(쇼핑몰 · 단골 가게의 보내기 전)는 빼고 API 거래처 보내기 전은 남긴다', () => {
  assert.deepEqual(
    ['API', 'BROWSER', 'MANUAL'].map((orderMethod) => isListedOrder({ status: 'READY_TO_SEND', orderMethod })),
    [true, false, false],
  )
  assert.equal(isListedOrder({ status: 'REQUESTED', orderMethod: 'BROWSER' }), true)
})

test('입고 확인: 받을 줄이 남은 주문 들어간 발주만, 쇼핑몰은 결제 확인 뒤에만', () => {
  const lines = [{ id: 1, remainingQty: '0.000' }, { id: 2, remainingQty: '4.000' }]
  const order = { status: 'REQUESTED', orderMethod: 'MANUAL', paymentStatus: 'UNKNOWN', lines }
  assert.deepEqual(receivableLines(order).map((line) => line.id), [2])
  assert.equal(canReceive(order), true)
  assert.equal(canReceive({ ...order, status: 'PARTIALLY_RECEIVED' }), true)
  assert.equal(canReceive({ ...order, lines: [lines[0]] }), false) // 다 받았거나 정리한 줄만
  assert.equal(canReceive({ ...order, status: 'READY_TO_SEND' }), false) // 주문 대기
  assert.equal(canReceive({ ...order, status: 'RECEIVED' }), false)
  assert.equal(canReceive({ ...order, orderMethod: 'BROWSER', paymentStatus: 'PENDING' }), false) // 주문서만 만들고 결제 전
  assert.equal(canReceive({ ...order, orderMethod: 'BROWSER', paymentStatus: 'PAID' }), true)
  assert.equal(canReceive(undefined), false)
})

test('안 온 수량 정리: 주문 들어간 발주의 다 받지 않은 줄만', () => {
  const order = { status: 'PARTIALLY_RECEIVED', orderMethod: 'MANUAL', paymentStatus: 'UNKNOWN' }
  assert.equal(canCloseLine(order, { lineStatus: 'PARTIALLY_RECEIVED' }), true)
  assert.equal(canCloseLine(order, { lineStatus: 'ORDERED' }), true)
  assert.equal(canCloseLine(order, { lineStatus: 'RECEIVED' }), false)
  assert.equal(canCloseLine(order, { lineStatus: 'CLOSED_REMAINING' }), false)
  assert.equal(canCloseLine({ ...order, status: 'READY_TO_SEND' }, { lineStatus: 'ORDERED' }), false) // 보내기 전: 서버 409
  assert.equal(canCloseLine({ ...order, status: 'NEEDS_CHECK' }, { lineStatus: 'ORDERED' }), false) // 결과 확인 필요: 서버 409
  assert.equal(canCloseLine({ ...order, orderMethod: 'BROWSER', paymentStatus: 'PENDING' }, { lineStatus: 'ORDERED' }), false)
  assert.equal(canCloseLine({ ...order, orderMethod: 'BROWSER', paymentStatus: 'PAID' }, { lineStatus: 'ORDERED' }), true)
})

test('발주 취소: 직접 주문 · 보내기 전, 아무것도 안 왔고 끝나지 않은 발주만', () => {
  const lines = [{ arrivedQty: '0.000' }, { arrivedQty: 0 }]
  const manual = { status: 'REQUESTED', orderMethod: 'MANUAL', lines }
  assert.equal(canCancel(manual), true)
  assert.equal(canCancel({ ...manual, lines: [{ arrivedQty: '1.000' }] }), false) // 도착한 수량 있음: 서버 409
  assert.equal(canCancel({ ...manual, status: 'RECEIVED' }), false)
  assert.equal(canCancel({ ...manual, status: 'CANCELED' }), false)
  assert.equal(canCancel({ ...manual, status: 'NEEDS_CHECK' }), false)
  assert.equal(canCancel({ ...manual, orderMethod: 'BROWSER' }), false) // 이미 보낸 쇼핑몰 주문: 서버 400
  assert.equal(canCancel({ ...manual, orderMethod: 'BROWSER', status: 'READY_TO_SEND' }), true)
})

test('바로 주문하기로 함께 주문되는 품목: 고른 후보 거래처의 쇼핑몰 주문 대기 품목', () => {
  const queues = [
    { supplierId: 3, orderMethod: 'BROWSER', lines: [{ itemName: '버터' }, { itemName: '우유' }, { itemName: '우유' }] },
    { supplierId: 7, orderMethod: 'MANUAL', lines: [{ itemName: '두부' }] },
  ]
  assert.deepEqual(queuedCompanions(queues, candidateView(C2)), ['버터', '우유']) // 겹치는 이름은 하나로
  assert.deepEqual(queuedCompanions([], candidateView(C2)), []) // 주문 대기가 없으면 혼자 주문
  assert.deepEqual(queuedCompanions(undefined, candidateView(C2)), []) // 주문 대기를 못 읽었으면 안내하지 않는다
  assert.deepEqual(queuedCompanions(queues, candidateView(C1)), []) // 아직 거래처가 아닌 새 쇼핑몰 후보
  assert.deepEqual(queuedCompanions(queues, { ...candidateView(C2), supplierId: 7, manual: true }), []) // 단골 가게
  assert.deepEqual(queuedCompanions(queues, candidateView({ ...C2, supplierId: 7 })), []) // 같은 거래처라도 쇼핑몰 주문 대기만
  assert.deepEqual(queuedCompanions(queues, null), [])
  // 이 제안의 품목 줄은 뺀다 (승인 직후 다시 읽은 주문 대기)
  const after = [{ supplierId: 3, orderMethod: 'BROWSER', lines: [{ itemId: 1, itemName: '버터' }, { itemId: 86, itemName: '원두' }] }]
  assert.deepEqual(queuedCompanions(after, candidateView(C2), 86), ['버터'])
})

test('묶음 주소: 품목마다 작업(j) · 제안(s) 번호를 담고 그대로 읽는다', () => {
  const path = batchPath([{ itemId: 86, next: { kind: 'job', jobId: 61 } }, { itemId: '87', next: { kind: 'suggestion', suggestionId: 9 } }])
  assert.equal(path, '/orders/recommendation/batch?items=86:j61,87:s9')
  assert.deepEqual(parseBatch('86:j61,87:s9'), [{ itemId: 86, jobId: 61, suggestionId: null }, { itemId: 87, jobId: null, suggestionId: 9 }])
  // 모양이 틀린 칸 · 겹친 품목 · 빈 값은 뺀다
  assert.deepEqual(parseBatch('86:j61,86:s3,x:j1,88:z2,,89'), [{ itemId: 86, jobId: 61, suggestionId: null }])
  assert.deepEqual(parseBatch(null), [])
})

test('묶음 품목 상태: 결정 전 제안 · 찾는 중 · 찾지 못함 · 이미 끝남', () => {
  const live = { suggestionId: 12, status: 'PENDING', payload: { itemId: 86 } }
  const job = { itemId: 86, jobId: 61, suggestionId: null }
  const made = { itemId: 87, jobId: null, suggestionId: 9 }
  // 결정 전 목록에 그 품목이 있으면 준비됨 (수량을 고친 새 버전도 같은 품목)
  assert.deepEqual(batchRow(job, { open: [live] }), { state: 'ready', suggestion: live })
  assert.equal(batchRow(job, { job: { data: { status: 'RUNNING' } } }).state, 'searching')
  assert.equal(batchRow(job, { job: { data: undefined } }).state, 'searching')
  assert.deepEqual(batchRow(job, { job: { data: { status: 'FAILED', errorCode: 'GENERATION_FAILED' } } }), { state: 'failed', errorCode: 'GENERATION_FAILED' })
  assert.deepEqual(batchRow(job, { job: { isError: true } }), { state: 'failed', errorCode: null })
  // 작업이 끝나 제안을 만들었는데 목록에 아직 없으면: 그 제안을 읽는 동안 찾는 중, 읽으면 상태대로
  const done = { data: { status: 'SUCCEEDED', suggestionId: 40 } }
  assert.equal(batchRow(job, { job: done }).state, 'searching')
  assert.equal(batchRow(job, { job: done, fetched: { data: { suggestionId: 40, status: 'PENDING' } } }).state, 'ready')
  assert.deepEqual(batchRow(job, { job: done, fetched: { data: { suggestionId: 40, status: 'APPROVED' } } }), { state: 'closed', status: 'APPROVED' })
  assert.equal(batchRow(made, { fetched: { data: { status: 'ON_HOLD' } } }).state, 'ready')
  assert.deepEqual(batchRow(made, { fetched: { isError: true } }), { state: 'failed', errorCode: null })
  assert.match(batchClosedText('APPROVED'), /함께 담겨요/)
  assert.equal(batchClosedText('SUPERSEDED'), '이미 끝난 제안이에요')
})

test('묶음 미리보기: 쇼핑몰마다 주문서 하나, 합계, 묶음 밖에서 먼저 담은 품목', () => {
  const names = { suppliers: [{ id: 3, name: '새벽곳간' }], malls: [{ mallKey: 'hanbaguni', mallName: '한바구니' }] }
  const s = (itemId, title, candidate) => ({ suggestionId: itemId, title, payload: { itemId, candidates: [candidate] } })
  const milk = s(1, '우유 발주', { ...C2, totalAmount: '10000' })
  const butter = s(2, '버터 발주', { ...C2, totalAmount: '20000' })
  const beans = s(3, '원두 발주', { ...C1, mallKey: 'hanbaguni', totalAmount: null })
  const queues = [{ supplierId: 3, orderMethod: 'BROWSER', lines: [{ itemId: 2, itemName: '버터' }, { itemId: 5, itemName: '시럽' }] }]
  const plan = batchPlan([milk, butter, beans], names, queues)
  assert.equal(plan.total, 30000)
  assert.equal(plan.unpriced, 1)
  assert.deepEqual(plan.groups.map((g) => [g.place, g.items, g.companions]), [
    ['새벽곳간', ['우유', '버터'], ['시럽']], // 버터는 묶음 품목이라 '함께'에서 뺀다
    ['한바구니', ['원두'], []],
  ])
  assert.deepEqual(batchPlan([], names, queues), { groups: [], total: 0, unpriced: 0 })
  assert.equal(batchItemName({ title: '우유 발주', payload: { candidates: [C2] } }), '우유')
})

test('발주 수정에서 고른 후보: 탭 저장소에 제안 번호별로 남기고, 없으면 추천 후보', () => {
  const store = new Map()
  const storage = { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, v) }
  assert.deepEqual(readBatchPicks(storage), {})
  saveBatchPick(storage, 9, 'C2')
  saveBatchPick(storage, 10, 'C1')
  assert.deepEqual(readBatchPicks(storage), { 9: 'C2', 10: 'C1' })
  const suggestion = { suggestionId: 9, payload: { candidates: [C1, C2] } }
  assert.equal(pickedCandidate(suggestion, readBatchPicks(storage)).candidateId, 'C2')
  assert.equal(pickedCandidate({ ...suggestion, suggestionId: 11 }, readBatchPicks(storage)).candidateId, 'C1') // 고른 적 없음 → 추천
  assert.equal(pickedCandidate({ suggestionId: 9, payload: { candidates: [C1] } }, { 9: 'C2' }).candidateId, 'C1') // 새 버전에 없는 후보 → 추천
  assert.equal(pickedCandidate({ suggestionId: 9, payload: { candidates: [] } }, {}), null)
  // 깨진 값 · 저장소 없음 · 쓰기 실패에도 멈추지 않는다
  store.set(BATCH_PICKS_KEY, '[1]')
  assert.deepEqual(readBatchPicks(storage), {})
  store.set(BATCH_PICKS_KEY, '{oops')
  assert.deepEqual(readBatchPicks(storage), {})
  assert.deepEqual(readBatchPicks(null), {})
  assert.deepEqual(saveBatchPick({ getItem: () => null, setItem: () => { throw new Error('full') } }, 1, 'C1'), { 1: 'C1' })
})

test('묶음 체크: 보류한 제안은 처음에 빼고, 사장님이 누른 값이 우선', () => {
  const row = (itemId, status) => ({ entry: { itemId }, suggestion: { status } })
  assert.equal(batchChecked(row(1, 'PENDING'), new Map()), true)
  assert.equal(batchChecked(row(1, 'ON_HOLD'), new Map()), false)
  assert.equal(batchChecked(row(1, 'ON_HOLD'), new Map([[1, true]])), true)
  assert.equal(batchChecked(row(1, 'PENDING'), new Map([[1, false]])), false)
})

test('묶음 미리보기는 고른 후보로 쇼핑몰 · 금액을 정한다', () => {
  const names = { suppliers: [{ id: 3, name: '새벽곳간' }], malls: [{ mallKey: 'saebyeok', mallName: '새벽곳간몰' }] }
  const suggestion = { suggestionId: 9, title: '원두 발주', payload: { itemId: 1, candidates: [{ ...C1, totalAmount: '241000' }, { ...C2, totalAmount: '247500' }] } }
  assert.deepEqual(batchPlan([suggestion], names, [], {}).groups.map((g) => g.place), ['새벽곳간몰'])
  const picked = batchPlan([suggestion], names, [], { 9: 'C2' })
  assert.deepEqual(picked.groups.map((g) => g.place), ['새벽곳간'])
  assert.equal(picked.total, 247500)
})

test('묶음 품목의 대안 탐색: 찾는 중이면 주문을 막고, 못 찾으면 원래 추천 그대로 + 안내', () => {
  const live = { suggestionId: 12, status: 'PENDING', payload: { itemId: 86 } }
  const entry = { itemId: 86, jobId: null, suggestionId: 12 }
  const alt = (job) => ({ job, suggestionId: 12 })
  // 대안을 찾는 동안은 옛 제안이 목록에 있어도 찾는 중
  assert.deepEqual(batchRow(entry, { open: [live], alt: alt({ data: { status: 'RUNNING' } }) }), { state: 'searching', alternatives: true })
  assert.deepEqual(batchRow(entry, { open: [live], alt: alt({ data: undefined }) }), { state: 'searching', alternatives: true })
  // 못 찾음 · 작업을 못 읽음: 원래 제안 그대로, 안내만 붙인다
  assert.deepEqual(batchRow(entry, { open: [live], alt: alt({ data: { status: 'FAILED', errorCode: 'GENERATION_FAILED' } }) }), { state: 'ready', suggestion: live, altFailed: 'GENERATION_FAILED' })
  assert.deepEqual(batchRow(entry, { open: [live], alt: alt({ isError: true }) }), { state: 'ready', suggestion: live, altFailed: null })
  // 찾음: 새 버전(같은 품목)이 목록에 있으면 그것
  const next = { suggestionId: 13, status: 'PENDING', payload: { itemId: 86 } }
  assert.deepEqual(batchRow(entry, { open: [next], alt: alt({ data: { status: 'SUCCEEDED', suggestionId: 13 } }) }), { state: 'ready', suggestion: next })
  // 예전에 다른 제안으로 찾다 실패한 기록: 지금 제안과 다르면 안내를 붙이지 않는다 (같은 탭에서 같은 품목으로 새 묶음)
  const later = { suggestionId: 20, status: 'PENDING', payload: { itemId: 86 } }
  assert.deepEqual(batchRow(entry, { open: [later], alt: alt({ data: { status: 'FAILED', errorCode: 'GENERATION_FAILED' } }) }), { state: 'ready', suggestion: later })
  // 대안 탐색이 없으면 지금과 같다
  assert.deepEqual(batchRow(entry, { open: [live] }), { state: 'ready', suggestion: live })
})

test('대안 탐색 작업은 품목 번호별로 시작한 제안과 함께 남고, 주문을 마치면 지운다', () => {
  const store = new Map()
  const storage = { getItem: (k) => store.get(k) ?? null, setItem: (k, v) => store.set(k, v) }
  saveBatchAltJob(storage, 86, 61, 12)
  saveBatchAltJob(storage, 86, 62, 12) // 다시 찾으면 마지막 작업
  saveBatchAltJob(storage, 87, 70, 15)
  saveBatchPick(storage, 12, 'C2')    // 고른 후보와 따로 둔다
  saveBatchPick(storage, 15, 'C1')
  assert.deepEqual(readBatchAltJobs(storage), { 86: { jobId: 62, suggestionId: 12 }, 87: { jobId: 70, suggestionId: 15 } })
  // 승인한 품목(86 · 제안 12)만 지운다
  forgetBatchItems(storage, { itemIds: [86], suggestionIds: [12] })
  assert.deepEqual(readBatchAltJobs(storage), { 87: { jobId: 70, suggestionId: 15 } })
  assert.deepEqual(readBatchPicks(storage), { 15: 'C1' })
  // 예전 형식(작업 번호만) · 깨진 칸은 읽지 않는다
  store.set(BATCH_ALT_JOBS_KEY, JSON.stringify({ 86: 61, 87: { jobId: 70 }, 88: { jobId: 71, suggestionId: 16 } }))
  assert.deepEqual(readBatchAltJobs(storage), { 88: { jobId: 71, suggestionId: 16 } })
})

test('한 번에 주문하기 결과 안내: 승인 일부 실패와 주문서 실패를 함께 알린다', () => {
  // 승인 1개 실패 + 쇼핑몰 연결이 필요해 주문서 실패
  const auth = batchResultNotice({ approvedCount: 2, failedCount: 1, madeCount: 0, notMade: [{ supplierName: '새벽곳간', code: 'MALL_AUTH_REQUIRED', message: '연결 필요' }] })
  assert.match(auth.text, /^1개는 승인하지 못했어요/)
  assert.match(auth.text, /2개는 승인했어요/)
  assert.match(auth.text, /새벽곳간 연결이 필요해 주문서를 만들지 못했어요/)
  assert.deepEqual([auth.tone, auth.action], ['error', 'mall'])
  // 승인 1개 실패 + 다른 이유로 주문서 실패 + 다른 주문서는 만듦
  const other = batchResultNotice({ approvedCount: 3, failedCount: 1, madeCount: 1, notMade: [{ supplierName: '한바구니', code: 'REQUEST_FAILED', message: '실행기에 연결하지 못했어요' }] })
  assert.match(other.text, /주문서 1개를 만들고 있어요/)
  assert.match(other.text, /주문서 1개를 만들지 못했어요 \(실행기에 연결하지 못했어요\)/)
  assert.equal(other.action, 'queue')
  // 승인만 일부 실패, 주문서는 다 만듦
  const onlyFailed = batchResultNotice({ approvedCount: 1, failedCount: 2, madeCount: 1 })
  assert.equal(onlyFailed.text, '2개는 승인하지 못했어요. 품목 아래 이유를 확인해 주세요. 1개는 승인했어요. 주문서 1개를 만들고 있어요.')
  assert.equal(onlyFailed.action, null)
})

test('발주 현황 처음 탭: 제안을 처음 받았을 때 한 번 정하고, 받는 중에는 정하지 않는다', () => {
  assert.equal(firstOrderTab({ isPending: true }), null)
  assert.equal(firstOrderTab({ isSuccess: true, data: [{ suggestionId: 1 }] }), 'review')
  assert.equal(firstOrderTab({ isSuccess: true, data: [] }), 'progress')
  assert.equal(firstOrderTab({ isError: true }), 'progress')
})
