import test from 'node:test'
import assert from 'node:assert/strict'
import { homePreviewTasks, homeShortageSummary, labelOf, statusText, suggestionLink } from './homeAnalysisModel.js'

test('제안 링크는 유형별 검토 화면으로 연결한다', () => {
  assert.equal(suggestionLink('COUPON', 7), '/promotions/7')
  assert.equal(suggestionLink('PURCHASE', 7), '/orders/recommendation')
  assert.equal(suggestionLink('MENU', 7), '/menu/recommendations?suggestionId=7')
  assert.equal(suggestionLink('MENU', null), null)
  assert.equal(suggestionLink(undefined, 7), null)
})

test('운영 제안은 발주·메뉴·쿠폰의 첫 제안과 금융 안내 자리를 유지한다', () => {
  const tasks = homePreviewTasks({ content: [
    { suggestionId: 1, suggestionType: 'PURCHASE', title: '우유 발주', status: 'PENDING' },
    { suggestionId: 2, suggestionType: 'RECIPE_DRAFT', title: '레시피 초안', status: 'PENDING' },
    { suggestionId: 3, suggestionType: 'MENU', title: '유자 라떼', status: 'PENDING' },
    { suggestionId: 4, suggestionType: 'COUPON', title: '점심 할인', status: 'PENDING' },
    { suggestionId: 5, suggestionType: 'MENU', title: '바닐라 라떼', status: 'PENDING' },
  ] })
  assert.equal(tasks.length, 4)
  assert.equal(tasks[0].title, '우유 발주')
  assert.equal(tasks[1].title, '유자 라떼')
  assert.equal(tasks[1].suggestionId, 3)
  assert.equal(tasks[2].title, '점심 할인')
  assert.equal(tasks[3].to, '/finance/funds')
  assert.equal(tasks[3].suggestionId, undefined)
  const empty = homePreviewTasks({ content: [] })
  assert.deepEqual(empty.map((task) => task.type), ['PURCHASE', 'MENU', 'COUPON', 'FINANCE'])
  assert.ok(empty.every((task) => task.suggestionId === undefined && task.urgency === undefined))
  assert.equal(labelOf({ MENU: '메뉴' }, 'MENU'), '메뉴')
  assert.equal(statusText('PENDING'), '검토 대기')
})

test('부족 재고는 이름 두 개와 나머지 수량을 한 줄로 정리한다', () => {
  assert.equal(homeShortageSummary({ totalElements: 3, content: [{ name: '당근' }, { name: '딸기' }] }), '당근, 딸기 외 1개 부족')
  assert.equal(homeShortageSummary({ totalElements: 1, content: [{ name: '우유' }] }), '우유 부족')
  assert.equal(homeShortageSummary({ totalElements: 0, content: [] }), '')
})

test('실제 부족 재고는 일반 발주 제안보다 우선하며 발주 한 자리에 긴급으로 표시한다', () => {
  const suggestions = { content: [{ suggestionId: 1, suggestionType: 'PURCHASE', title: '다음 주 발주', urgency: 'NORMAL', status: 'PENDING' }] }
  const tasks = homePreviewTasks(suggestions, { totalElements: 1, content: [{ name: '크림치즈' }] })
  assert.equal(tasks.length, 4)
  assert.deepEqual(tasks[0], { type: 'PURCHASE', label: '발주', title: '크림치즈 부족', urgency: 'URGENT', isShortage: true, to: '/inventory?status=SHORTAGE' })
  assert.equal(homePreviewTasks(suggestions, { totalElements: 0, content: [] })[0].title, '다음 주 발주')
  assert.equal(homePreviewTasks(suggestions)[0].urgency, 'NORMAL')
})
