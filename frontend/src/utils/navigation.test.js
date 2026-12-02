import test from 'node:test'
import assert from 'node:assert/strict'
import { activeTabForPath, tabMatchesPath } from './navigation.js'

const tabs = [
  { to: '/inventory', label: '재고', also: ['/orders', '/receiving'] },
  { to: '/menu', label: '메뉴' },
  { to: '/', label: '홈', also: ['/home/calm'] },
  { to: '/finance', label: '금융', also: ['/sales'] },
  { to: '/benefits', label: '혜택', also: ['/promotions', '/sales/promotions'] },
]

test('주요 경로와 끝의 슬래시로 현재 탭을 찾는다', () => {
  for (const tab of tabs) {
    assert.equal(activeTabForPath(tabs, tab.to), tab)
    if (tab.to !== '/') assert.equal(activeTabForPath(tabs, `${tab.to}/`), tab)
  }
})

test('매출 캘린더와 메뉴 추가 결과도 경로로 원래 탭을 찾는다', () => {
  assert.equal(activeTabForPath(tabs, '/sales/calendar')?.label, '금융')
  assert.equal(activeTabForPath(tabs, '/menu/recommendations/added')?.label, '메뉴')
})

test('발주·입고 별칭과 그 하위 화면은 재고 탭이다', () => {
  for (const path of ['/orders', '/orders/123', '/orders/123/direct', '/receiving', '/receiving/123']) {
    assert.equal(activeTabForPath(tabs, path)?.label, '재고')
  }
})

test('홈 루트가 다른 모든 경로를 삼키지 않고 기존 홈 별칭도 인식한다', () => {
  assert.equal(tabMatchesPath(tabs[2], '/sales'), false)
  assert.equal(activeTabForPath(tabs, '/home/calm')?.label, '홈')
})

test('이름 앞부분만 같은 다른 경로와 설정은 탭으로 오인하지 않는다', () => {
  for (const path of ['/salesforce', '/menu-other', '/orders-old', '/settings', '/settings/store']) {
    assert.equal(activeTabForPath(tabs, path), undefined)
  }
})

test('표시 제목을 바꿔도 탭 판별은 변하지 않는다', () => {
  const renamed = tabs.map((tab) => ({ ...tab, label: `${tab.label} 새 제목` }))
  assert.equal(activeTabForPath(renamed, '/sales/calendar'), renamed[3])
})


test('기존 프로모션·혜택 성과 경로는 금융보다 구체적인 혜택 탭으로 연결한다', () => {
  for (const path of ['/benefits', '/benefits/performance', '/promotions', '/promotions/123', '/sales/promotions']) {
    assert.equal(activeTabForPath(tabs, path)?.label, '혜택')
    assert.equal(activeTabForPath([...tabs].reverse(), path)?.label, '혜택')
  }
  assert.equal(activeTabForPath(tabs, '/finance/funds')?.label, '금융')
  assert.equal(activeTabForPath(tabs, '/sales/costs/manage')?.label, '금융')
})
