import test from 'node:test'
import assert from 'node:assert/strict'
import { baseText, cleanDecimalInput, formatQty, formatStockTime, hasPack, localInputToIso, signedQty, toLocalInputValue, sortByStatus, stockQtyText, thresholdText, toBaseQty, policyAction, statusHint, reorderBasisLines, reorderSettingBody, REORDER_MODE_LABEL } from './display.js'

test('시각 글자: 한국 시간, 올해가 아니면 연도를 붙인다', () => {
  const now = new Date('2026-12-01T03:00:00Z')
  assert.equal(formatStockTime('2026-11-30T07:50:00Z', now), '11월 30일 오후 4:50')
  assert.equal(formatStockTime('2025-11-23T21:00:00Z', now), '2025년 11월 24일 오전 6:00')
  assert.equal(formatStockTime(null, now), '')
})

const milk = { unit: 'ML', purchaseUnit: '팩', packSize: 1000 }

test('수량 글자: 구매 단위 + 관리 단위, 포장 없음, 초기 재고 없음, 음수', () => {
  assert.equal(stockQtyText({ ...milk, estimatedQty: 4000 }), '추정 4팩 (4,000ml)')
  assert.equal(stockQtyText({ ...milk, estimatedQty: 4300 }), '추정 4.3팩 (4,300ml)')
  assert.equal(stockQtyText({ ...milk, estimatedQty: 0 }), '추정 0팩 (0ml)')
  assert.equal(stockQtyText({ unit: 'EA', purchaseUnit: null, packSize: null, estimatedQty: 117.086 }), '추정 117.086개')
  assert.equal(stockQtyText({ ...milk, estimatedQty: null }), '수량 모름')
  assert.equal(stockQtyText({ ...milk, estimatedQty: -200 }), '추정 -0.2팩 (-200ml)')
})

test('기준 · 변동 글자', () => {
  assert.equal(thresholdText(null, 'ML'), '기준 산정 전')
  assert.equal(thresholdText(1500, 'G'), '1,500g')
  assert.equal(thresholdText(117.086, 'EA'), '117.1개')
  assert.equal(formatQty('0.125', 'G'), '0.125g')
  assert.equal(signedQty(2000, 'ML'), '+2,000ml')
  assert.equal(signedQty(-18, 'G'), '-18g')
  assert.equal(baseText({ baseAt: null }), '초기 재고 입력 전')
  assert.equal(baseText({ baseAt: '2026-11-30T07:50:00Z', baseType: 'COUNT' }), '11월 30일 오후 4:50 실사 기준')
})

test('입력 환산: 팩 + ml 합치기, 빈 칸 0, 소수 셋째 자리, 잘못된 값', () => {
  assert.equal(toBaseQty({ packs: '5', base: '300' }, 1000), 5300)
  assert.equal(toBaseQty({ packs: '0.5' }, 1000), 500)
  assert.equal(toBaseQty({ base: '250' }, null), 250)
  assert.equal(toBaseQty({ packs: '2' }, null), 0) // 포장 규격이 없으면 구매 단위 입력을 숨긴다
  assert.equal(toBaseQty({ packs: '1.1' }, 0.3333), 0.367)
  assert.equal(toBaseQty({}, 1000), 0)
  assert.equal(toBaseQty({ packs: '-1' }, 1000), null)
  assert.equal(toBaseQty({ base: 'abc' }, 1000), null)
})

test('입력 칸 정리 · 일시 변환', () => {
  assert.equal(cleanDecimalInput('1,2a3.4567'), '123.456')
  assert.equal(cleanDecimalInput('0.5.5'), '0.55')
  assert.equal(cleanDecimalInput(''), '')
  const local = new Date(2026, 11, 1, 9, 5, 7) // 이 기기 시간대 2026-12-01 09:05:07
  assert.equal(toLocalInputValue(local), '2026-12-01T09:05:07') // 초를 자르지 않는다
  assert.equal(localInputToIso('2026-12-01T09:05:07'), local.toISOString())
  assert.equal(localInputToIso('2026-12-01T09:05'), new Date(2026, 11, 1, 9, 5).toISOString()) // 사장님이 분까지만 고친 값도 받는다
  assert.equal(localInputToIso(''), null)
  assert.equal(localInputToIso('abc'), null)
})

test('상태 순 정렬은 서버의 이름 순을 유지한다', () => {
  const rows = [
    { name: '가', status: 'ENOUGH' }, { name: '나', status: 'SHORTAGE' }, { name: '다', status: 'NO_THRESHOLD' },
    { name: '라', status: 'CHECK_NEEDED' }, { name: '마', status: 'SHORTAGE' }, { name: '바', status: 'NOT_INITIALIZED' },
  ]
  assert.deepEqual(sortByStatus(rows).map((row) => row.name), ['나', '마', '라', '바', '다', '가'])
})

test('포장 여부: 포장 크기가 1이면 낱개 품목으로 본다', () => {
  assert.equal(hasPack({ purchaseUnit: '팩', packSize: 1000 }), true)
  assert.equal(hasPack({ purchaseUnit: '개', packSize: 1 }), false)
  assert.equal(hasPack({ purchaseUnit: '봉', packSize: 0.5 }), true)
  assert.equal(hasPack({ purchaseUnit: null, packSize: 1000 }), false)
  assert.equal(hasPack({ purchaseUnit: '팩', packSize: null }), false)
})

test('기본 시각: 초기 재고를 넣고 같은 분에 실사 · 폐기해도 시각이 기준점보다 뒤다', () => {
  // 세 화면은 열 때 지금 시각을 기본값으로 쓴다 (toLocalInputValue → 저장 때 localInputToIso)
  // 서버 규칙: 실사는 기준점과 같은 시각이면 409, 실사 · 폐기는 기준점 이전 · 같은 시각이면 400 (domain.md 재고 계산)
  const sentAt = (opened) => localInputToIso(toLocalInputValue(opened))
  const initial = sentAt(new Date(2026, 11, 1, 16, 51, 10))   // 초기 재고 화면을 연 시각
  const count = sentAt(new Date(2026, 11, 1, 16, 51, 40))     // 저장 뒤 30초 만에 실사 화면
  const discard = sentAt(new Date(2026, 11, 1, 16, 51, 55))   // 이어서 폐기 화면
  assert.ok(new Date(initial) < new Date(count), `${initial} < ${count}`)
  assert.ok(new Date(count) < new Date(discard), `${count} < ${discard}`)
  assert.equal(new Date(count).getSeconds(), 40)
})

test('기준 산정 전: 사유별 안내와 채우러 갈 곳 (#118 policy.reason)', () => {
  const row = (reason, extra = {}) => ({ itemId: 43, status: 'NO_THRESHOLD', policy: reason === undefined ? null : { reason }, ...extra })
  assert.match(statusHint(row('NO_USAGE')), /레시피가 없어/)
  assert.deepEqual(policyAction(row('NO_USAGE')), { to: '/menu', label: '메뉴 레시피에 넣으러 가기' })
  assert.deepEqual(policyAction(row('NO_SUPPLIER')), { to: '/inventory/items/43/edit', label: '공급처 정하러 가기' })
  assert.deepEqual(policyAction(row('NO_LEAD_TIME')), { to: '/inventory/items/43/edit', label: '배송 기간 입력하러 가기' })
  assert.match(statusHint(row('NO_FORECAST')), /판매 예측이 아직 없어요/)
  assert.equal(policyAction(row('NO_FORECAST')), null)
  assert.equal(statusHint(row(undefined)), '발주 검토 기준을 아직 계산하지 않았어요')
  assert.equal(statusHint(row('SOMETHING_NEW')), '발주 검토 기준을 아직 계산하지 않았어요')
  // 다른 상태는 상태 설명 그대로, 갈 곳 없음
  assert.equal(statusHint({ status: 'SHORTAGE', policy: { reason: null } }), '발주 검토 기준 이하예요')
  assert.equal(policyAction({ itemId: 1, status: 'ENOUGH', policy: { reason: 'NO_USAGE' } }), null)
})

// ---- 부족 기준 설정 · 근거 (#327) ----

test('부족 기준 저장 본문: 팩으로 입력하면 관리 단위로 바꿔 보낸다', () => {
  assert.deepEqual(reorderSettingBody({ mode: 'MANUAL', bufferDays: 1, qty: { packs: '1.5', base: '' } }, milk),
    { mode: 'MANUAL', bufferDays: 1, manualReorderPoint: 1500 })
  assert.deepEqual(reorderSettingBody({ mode: 'MANUAL', bufferDays: 2, qty: { packs: '', base: '750' } }, { unit: 'G' }),
    { mode: 'MANUAL', bufferDays: 2, manualReorderPoint: 750 })
})

test('부족 기준 저장 본문: 자동이면 수량을 보내지 않고, 잘못된 수량이면 null', () => {
  assert.deepEqual(reorderSettingBody({ mode: 'AUTO', bufferDays: 3, qty: { packs: '5', base: '' } }, milk),
    { mode: 'AUTO', bufferDays: 3, manualReorderPoint: null })
  assert.equal(reorderSettingBody({ mode: 'MANUAL', bufferDays: 1, qty: { packs: '-1', base: '' } }, milk), null)
  assert.equal(reorderSettingBody({ mode: 'MANUAL', bufferDays: 1, qty: { packs: '', base: '' } }, milk), null)
  assert.equal(REORDER_MODE_LABEL.MANUAL, '직접 지정')
})

const errorPolicy = {
  reason: null, method: 'FORECAST_ERROR', protectionDays: 3, leadTimeDays: 2, bufferDays: 1,
  expectedUse: 24000, errorP95: 1800, sampleCount: 28, sampleFrom: '2026-11-04', sampleTo: '2026-12-01',
  usageScope: 'BASE_RECIPE', errorInSample: true, forecastModelVersion: 'lgbm-v2', calculatedAt: '2026-12-02T19:30:00Z',
  missingMenus: [],
}
const text = (lines) => lines.map((l) => `${l.label}: ${l.value}`).join('\n')

test('근거 ⓘ: 예측 오차 방식이면 보호 기간 · 예상 소모 · 오차 · 표본 · 범위를 보여 준다', () => {
  const lines = text(reorderBasisLines({ unit: 'ML', reorderMode: 'AUTO', reorderPoint: 25800, policy: errorPolicy }))
  assert.match(lines, /기준: 자동 25,800ml/)
  assert.match(lines, /보호 기간: 배송 2일 \+ 여유 1일 = 3일/)
  assert.match(lines, /예상 소모: 24,000ml/)
  assert.match(lines, /예측 오차 95%: \+1,800ml/)
  assert.match(lines, /표본: 28개 \(11월 4일 ~ 12월 1일 시작\)/)
  assert.match(lines, /옵션 · 주문 유형 사용량 미반영/)
  assert.match(lines, /예측 버전: lgbm-v2/)
})

test('근거 ⓘ: 실제 소모 방식 · 직접 지정이면 그에 맞게 보여 준다', () => {
  const policy = { ...errorPolicy, method: 'ACTUAL_USAGE', expectedUse: null, errorP95: null, actualUseP95: 24000, autoReorderPoint: 24000, errorInSample: false }
  const lines = text(reorderBasisLines({ unit: 'ML', mode: 'MANUAL', reorderPoint: 5000, policy }))
  assert.match(lines, /기준: 직접 지정 5,000ml/)
  assert.match(lines, /자동 계산값: 24,000ml/)
  assert.match(lines, /과거 실제 소모 95%: 24,000ml/)
  assert.doesNotMatch(lines, /예측 오차/)
})

test('근거 ⓘ: 기준을 정하지 못했으면 사유만 보여 준다', () => {
  const lines = reorderBasisLines({ unit: 'ML', reorderMode: 'AUTO', reorderPoint: null, policy: { reason: 'NOT_ENOUGH_HISTORY', sampleCount: 3 } })
  assert.equal(lines.length, 1)
  assert.equal(lines[0].label, '기준 산정 전')
  assert.match(lines[0].value, /판매 기록이 아직 적어/)
})
