import test from 'node:test'
import assert from 'node:assert/strict'
import { baseText, cleanDecimalInput, formatQty, formatStockTime, hasPack, localInputToIso, signedQty, toLocalInputValue, sortByStatus, stockQtyText, thresholdText, toBaseQty } from './display.js'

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
  const local = new Date(2026, 11, 1, 9, 5) // 이 기기 시간대 2026-12-01 09:05
  assert.equal(toLocalInputValue(local), '2026-12-01T09:05')
  assert.equal(localInputToIso('2026-12-01T09:05'), local.toISOString())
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
