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

test('운영 제안은 유형별 첫 항목을 보여 주고 세트 제안은 제외한다', () => {
  const tasks = homePreviewTasks({ content: [
    { suggestionId: 1, suggestionType: 'PURCHASE', title: '우유 발주', status: 'PENDING' },
    { suggestionId: 2, suggestionType: 'MENU', title: '아침 세트', status: 'PENDING' },
    { suggestionId: 3, suggestionType: 'MENU', title: '유자 라떼', status: 'PENDING' },
  ] })
  assert.equal(tasks.length, 4)
  assert.equal(tasks[0].title, '우유 발주')
  assert.equal(tasks[1].title, '유자 라떼')
  assert.equal(tasks[1].to, '/menu/recommendations?suggestionId=3')
  assert.equal(tasks[2].title, undefined)
  assert.equal(labelOf({ MENU: '메뉴' }, 'MENU'), '메뉴')
  assert.equal(statusText('PENDING'), '검토 대기')
})

test('부족 재고는 이름 두 개와 나머지 수량을 한 줄로 정리한다', () => {
  assert.equal(homeShortageSummary({ totalElements: 3, content: [{ name: '당근' }, { name: '딸기' }] }), '당근, 딸기 외 1개 부족')
  assert.equal(homeShortageSummary({ totalElements: 1, content: [{ name: '우유' }] }), '우유 부족')
  assert.equal(homeShortageSummary({ totalElements: 0, content: [] }), '')
})
