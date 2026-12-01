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

test('임시 매출 조회는 선택일 하루와 정확히 7일 전 하루를 사용하고 날짜 오류·미래 조회를 막는다', async () => {
  const { homeSalesPreviewParams } = await import('./homeModel.js')
  assert.deepEqual(homeSalesPreviewParams('2026-11-23', '2026-12-01'), { from: '2026-11-23', to: '2026-11-23', groupBy: 'DAY', compareFrom: '2026-11-16', compareTo: '2026-11-16' })
  assert.equal(homeSalesPreviewParams('2026-01-03', '2026-12-01').compareFrom, '2025-12-27')
  assert.equal(homeSalesPreviewParams('2026-02-30', '2026-12-01'), null)
  assert.equal(homeSalesPreviewParams('', '2026-12-01'), null)
  assert.equal(homeSalesPreviewParams('2026-12-02', '2026-12-01'), null)
  assert.equal(homeComparisonLabel({ comparison: { from: '2026-11-16' } }, { isToday: false }), '11월 16일 하루 전체와 비교')
})

test('재고 과거 조회는 한국 날짜의 마지막 시각이며 현재/미래/잘못된 날짜는 과거 조회하지 않는다', async () => {
  const { homeInventoryPreviewAt } = await import('./homeModel.js')
  assert.equal(homeInventoryPreviewAt('2026-11-23', '2026-12-01'), '2026-11-23T23:59:59.999999+09:00')
  for (const date of ['2026-12-01', '2026-12-02', '', '2026-02-30']) assert.equal(homeInventoryPreviewAt(date, '2026-12-01'), null)
})

test('부족 카드는 서버 재고 0과 발주 검토 기준을 보여 주고 AI 소진일·발주량을 추측하지 않는다', () => {
  const card = homeInventoryCard({ itemId: 1, name: '우유', status: 'SHORTAGE', estimatedQty: 0, reorderPoint: 1000, unit: 'ML' })
  assert.equal(card.severity, 'urgent')
  assert.match(card.title, /우유 재고가 부족/)
  assert.match(card.headline, /0ml 남음 · 발주 검토 기준 1000ml/)
  assert.equal(card.facts.find((fact) => fact.label === '추정 재고').value, '0ml')
  assert.doesNotMatch(JSON.stringify(card), /내일|하루 평균|AI 발주안|33,600/)
})

test('과거 카드는 현재 부족 판정·발주 기준을 숨기며 수량 미확보를 0으로 만들지 않는다', () => {
  const card = homeInventoryCard({ name: '우유', status: 'SHORTAGE', initialized: false, estimatedQty: null, reorderPoint: 1000, unit: 'ML' }, { historical: true })
  assert.equal(card.severity, 'normal')
  assert.equal(card.tag, '기준점 없음')
  assert.equal(card.facts.find((fact) => fact.label === '추정 재고').value, '확인 불가')
  assert.ok(!card.facts.some((fact) => fact.label === '발주 검토 기준'))
  assert.match(card.description, /0이라는 뜻은 아니/)
})
