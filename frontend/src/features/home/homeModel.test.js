import test from 'node:test'
import assert from 'node:assert/strict'
import { calendarEvents, calendarNotices, homeOpenState, inventoryTask, homeSectionError, homeComparisonLabel, homeInventoryCard } from './homeModel.js'

test('부분 캘린더의 출처 실패·목업·좌표 누락을 모두 표시하고 원본을 유지한다', () => {
  const data = { complete: false, sources: [
    { source: 'KASI', available: true, mock: true, omittedCount: 0 },
    { source: 'TOUR_API', available: false, error: { message: '행사 조회 실패' }, omittedCount: 2 },
  ], entries: { content: [{ id: 'h', type: 'HOLIDAY', source: 'KASI', mock: true, title: '성탄절', startDate: '2026-12-25', endDate: '2026-12-25' }] } }
  const original = structuredClone(data)
  assert.ok(calendarNotices(data).some((text) => text.includes('시연 데이터')))
  assert.ok(calendarNotices(data).some((text) => text.includes('행사 조회 실패')))
  assert.ok(calendarNotices(data).some((text) => text.includes('2건 제외')))
  assert.ok(calendarNotices(data).some((text) => text.includes('전체는 아니')))
  assert.match(calendarEvents(data)[0].description, /매장 휴무와는 별개/)
  assert.deepEqual(data, original)
})

test('공휴일·빈 일정·조회 실패와 실제 수량 0을 구분한다', () => {
  assert.deepEqual(calendarEvents(null), [])
  assert.equal(homeSectionError({ available: true, data: [] }, '실패'), null)
  assert.equal(homeSectionError({ available: false, error: { message: '조회 오류' } }, '실패'), '조회 오류')
  assert.equal(inventoryTask({ itemId: 1, status: 'SHORTAGE', estimatedQty: 0 }).tag, '부족')
  assert.equal(inventoryTask({ itemId: 2, status: 'NOT_INITIALIZED', estimatedQty: null }).tag, '초기 재고')
  assert.equal(inventoryTask({ itemId: 3, status: 'NO_THRESHOLD' }), null)
})

test('누락 시간표를 휴무로 만들지 않고 한국 요일/휴무/자정 넘는 영업을 구분한다', () => {
  assert.equal(homeOpenState({}, new Date('2026-11-30T16:00:00Z')).label, '영업시간 미설정')
  const store = { openHours: { mon: ['18:00', '02:00'], tue: ['09:00', '18:00'] }, closedDays: [] }
  assert.equal(homeOpenState(store, new Date('2026-11-30T16:00:00Z')).open, true) // 화요일 01시, 월요일 영업
  assert.equal(homeOpenState(store, new Date('2026-12-01T00:00:00Z')).open, true) // 화요일 09시
  assert.equal(homeOpenState({ ...store, closedDays: ['tue'] }, new Date('2026-12-01T00:00:00Z')).label, '오늘 휴무')
  assert.equal(homeOpenState({ openHours: { tue: ['09:00', '09:00'] } }, new Date('2026-12-01T00:00:00Z')).label, '영업시간 확인 필요')
})

test('지난주 하루 전체와 오늘 누적 비교는 진행 중임을 함께 안내한다', () => {
  assert.match(homeComparisonLabel({ comparison: { from: '2026-11-24' } }), /11월 24일 하루 전체와 비교 · 오늘은 진행 중/)
  assert.equal(homeComparisonLabel(null), '비교 자료 미확보')
})

test('부족 카드는 서버 재고 0과 발주 검토 기준을 보여 주고 AI 소진일·발주량을 추측하지 않는다', () => {
  const card = homeInventoryCard({ itemId: 1, name: '우유', status: 'SHORTAGE', estimatedQty: 0, reorderPoint: 1000, unit: 'ML' })
  assert.equal(card.severity, 'urgent')
  assert.match(card.title, /우유 재고가 부족/)
  assert.match(card.headline, /0ml 남음 · 발주 검토 기준 1000ml/)
  assert.equal(card.facts.find((fact) => fact.label === '추정 재고').value, '0ml')
  assert.doesNotMatch(JSON.stringify(card), /내일|하루 평균|AI 발주안|33,600/)
})

test('초기 재고가 없는 품목의 미확보 수량을 0으로 표시하지 않는다', () => {
  const card = homeInventoryCard({ name: '우유', status: 'NOT_INITIALIZED', estimatedQty: null, reorderPoint: null, unit: 'ML' })
  assert.equal(card.severity, 'normal')
  assert.equal(card.tag, '초기 재고')
  assert.equal(card.facts.find((fact) => fact.label === '추정 재고').value, '확인 불가')
  assert.equal(card.facts.find((fact) => fact.label === '발주 검토 기준').value, '확인 불가')
  assert.match(card.headline, /수량을 확인할 수 없어요/)
})

test('개 단위의 소수는 카드·상세에 정수 근삿값으로 표시하고 작은 양·음수·0을 구분한다', () => {
  const item = { name: '베이글', status: 'SHORTAGE', unit: 'EA', estimatedQty: 28, reorderPoint: 37.886 }
  const original = structuredClone(item)
  const card = homeInventoryCard(item)
  assert.equal(card.headline, '28개 남음 · 발주 검토 기준 약 38개')
  assert.equal(card.facts.find((fact) => fact.label === '발주 검토 기준').value, '약 38개')
  assert.deepEqual(item, original)
  assert.equal(homeInventoryCard({ ...item, status: 'CHECK_NEEDED', estimatedQty: -0.1 }).headline, '재고 기록을 확인해 주세요.')
  for (const [value, expected] of [[116.743, '약 117개'], [0, '0개'], [0.1, '1개 미만'], [-0.1, '기록 확인 필요'], [-1.8, '약 -2개'], [1000, '1,000개']]) {
    assert.equal(homeInventoryCard({ ...item, estimatedQty: value }).facts[0].value, expected)
  }
})
