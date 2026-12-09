import test from 'node:test'
import assert from 'node:assert/strict'
import { activeTabForPath, backTargetFor, cameFromApp, parentPath, rememberScreen, tabMatchesPath } from './navigation.js'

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

// routes.js 의 실제 경로 일부 (routes.js 는 화면 컴포넌트를 불러와 node 테스트에서 읽을 수 없다)
const routePaths = [
  '/', '/suggestions', '/onboarding/connect', '/onboarding/connect/auth',
  '/promotions', '/promotions/:id', '/promotions/:id/edit', '/promotions/coupons/:id',
  '/inventory', '/inventory/items/:id/edit', '/inventory/items/:id', '/inventory/adjust', '/inventory/adjust/discard',
  '/orders/recommendation', '/orders/recommendation/:suggestionId', '/orders/recommendation/jobs/:jobId', '/orders/recommendation/batch', '/orders/recommendation/batch/:suggestionId',
  '/orders/queue', '/orders/checkout', '/orders', '/orders/:id', '/orders/:id/direct', '/receiving', '/corrections/new', '/corrections/:id',
  '/menu', '/menu/:id/edit', '/sales', '/sales/weekly-analysis', '/sales/costs', '/sales/costs/:expenseId/edit',
  '/finance', '/finance/funds', '/finance/funds/calendar', '/benefits', '/benefits/performance', '/settings', '/settings/integrations', '/settings/integrations/malls',
  '/settings/integrations/malls/:mallKey/callback',
]

test('화면 구조상 한 단계 위 화면을 찾는다', () => {
  const cases = {
    '/inventory/items/5/edit': '/inventory/items/5',
    '/inventory/items/new/edit': '/inventory',
    '/menu/new/edit': '/menu',
    '/inventory/items/5': '/inventory',
    '/orders/queue': '/orders',
    '/orders/7/direct': '/orders/7',
    '/menu/3/edit': '/menu',
    '/sales/costs/9/edit': '/sales/costs',
    '/settings/integrations/malls/coupang/callback': '/settings/integrations/malls',
    '/onboarding/connect/auth': '/onboarding/connect',
    '/finance/funds/calendar': '/finance/funds',
  }
  for (const [path, parent] of Object.entries(cases)) assert.equal(parentPath(path, routePaths), parent, path)
})

test('주소의 고정 칸을 매개변수 화면으로 오인하지 않는다', () => {
  // '/orders/recommendation/jobs' 는 '/orders/recommendation/:suggestionId' 모양이지만 제안 상세가 아니다
  assert.equal(parentPath('/orders/recommendation/jobs/12', routePaths), '/orders/recommendation')
  assert.equal(parentPath('/orders/recommendation/12', routePaths), '/orders/recommendation')
  assert.equal(parentPath('/orders/recommendation/batch', routePaths), '/orders/recommendation')
  assert.equal(parentPath('/orders/recommendation/batch/12', routePaths), '/orders/recommendation/batch')
})

test('같은 화면의 두 주소는 하단 탭 주소로, 주소로 알 수 없는 화면은 정한 위 화면으로 간다', () => {
  assert.equal(parentPath('/sales/weekly-analysis', routePaths), '/finance')
  assert.equal(parentPath('/promotions/latte', routePaths), '/benefits')
  assert.equal(parentPath('/promotions/latte/edit', routePaths), '/promotions/latte')
  assert.equal(parentPath('/promotions/coupons/7', routePaths), '/benefits/performance')
  assert.equal(parentPath('/inventory/adjust/discard', routePaths), '/inventory')
  assert.equal(parentPath('/orders/checkout', routePaths), '/orders/queue')
  assert.equal(parentPath('/receiving', routePaths), '/orders')
  assert.equal(parentPath('/corrections/new', routePaths), '/receiving')
  assert.equal(parentPath('/corrections/c1', routePaths), '/receiving')
  assert.equal(parentPath('/settings/integrations/malls', routePaths), '/settings')
  assert.equal(parentPath('/settings/integrations', routePaths), '/settings')
})

test('설정에서 외부 쇼핑몰 연동에 들어갔다 ← 하면 POS 연동이 아니라 설정으로 돌아간다', () => {
  const at = (key, pathname) => ({ key, pathname })
  rememberScreen('POP', at('s7', '/settings'), at('s7', '/settings'), routePaths)
  rememberScreen('PUSH', at('s7', '/settings'), at('m7', '/settings/integrations/malls'), routePaths)
  assert.equal(backTargetFor('m7'), -1)
  // 발주 화면의 '쇼핑몰 다시 연결'로 들어왔으면 설정으로 간다
  rememberScreen('POP', at('o8', '/orders/queue'), at('o8', '/orders/queue'), routePaths)
  rememberScreen('PUSH', at('o8', '/orders/queue'), at('m8', '/settings/integrations/malls'), routePaths)
  assert.equal(backTargetFor('m8'), '/settings')
})

test('정정 요청을 마치고 진행 화면에 오면 ← 는 작성 화면이 아니라 입고 확인으로', () => {
  const at = (key, pathname) => ({ key, pathname })
  rememberScreen('POP', at('r3', '/receiving'), at('r3', '/receiving'), routePaths)
  rememberScreen('PUSH', at('r3', '/receiving'), at('n3', '/corrections/new'), routePaths)
  rememberScreen('PUSH', at('n3', '/corrections/new'), at('c3', '/corrections/c1'), routePaths)
  assert.equal(backTargetFor('c3'), '/receiving')
  // 입고 확인에서 바로 들어왔으면 기록을 되돌린다
  rememberScreen('POP', at('r4', '/receiving'), at('r4', '/receiving'), routePaths)
  rememberScreen('PUSH', at('r4', '/receiving'), at('c4', '/corrections/c1'), routePaths)
  assert.equal(backTargetFor('c4'), -1)
})

test('자금 흐름 캘린더의 ← 는 자금에서 왔으면 기록을 되돌리고, 다른 곳에서 왔으면 자금으로', () => {
  const at = (key, pathname) => ({ key, pathname })
  rememberScreen('POP', at('f5', '/finance/funds'), at('f5', '/finance/funds'), routePaths)
  rememberScreen('PUSH', at('f5', '/finance/funds'), at('k5', '/finance/funds/calendar'), routePaths)
  assert.equal(backTargetFor('k5'), -1)
  rememberScreen('POP', at('h6', '/'), at('h6', '/'), routePaths)
  rememberScreen('PUSH', at('h6', '/'), at('k6', '/finance/funds/calendar'), routePaths)
  assert.equal(backTargetFor('k6'), '/finance/funds')
})

test('첫 단계 화면 · 없는 주소는 위 화면이 없다', () => {
  for (const path of ['/suggestions', '/onboarding/connect', '/inventory', '/nope/1']) {
    assert.equal(parentPath(path, routePaths), undefined, path)
  }
})

test('← 는 위 화면이 바로 앞 기록이면 기록을 되돌리고, 아니면 위 화면으로 간다', () => {
  const at = (key, pathname) => ({ key, pathname })
  // 재고 → 품목 상세 → 품목 수정
  rememberScreen('POP', at('a', '/inventory'), at('a', '/inventory'), routePaths)
  rememberScreen('PUSH', at('a', '/inventory'), at('b', '/inventory/items/5'), routePaths)
  rememberScreen('PUSH', at('b', '/inventory/items/5'), at('c', '/inventory/items/5/edit'), routePaths)
  assert.equal(backTargetFor('c'), -1)
  assert.equal(backTargetFor('b'), -1)
  // 메뉴 화면의 알림에서 품목 상세로 바로 들어오면 재고로
  rememberScreen('PUSH', at('m', '/menu'), at('d', '/inventory/items/6'), routePaths)
  assert.equal(backTargetFor('d'), '/inventory')
  // 품목 상세가 자기 자리를 다른 품목 상세로 바꾸면 앞 기록(재고)을 물려받는다
  rememberScreen('REPLACE', at('b', '/inventory/items/5'), at('e', '/inventory/items/8'), routePaths)
  assert.equal(backTargetFor('e'), -1)
  // 기록을 되돌려 돌아와도 그 칸의 앞 기록을 기억한다
  rememberScreen('POP', at('c', '/inventory/items/5/edit'), at('b', '/inventory/items/5'), routePaths)
  assert.equal(backTargetFor('b'), -1)
  // 같은 화면의 다른 주소(/promotions)에서 왔으면 위 화면(/benefits)과 같은 곳으로 본다
  rememberScreen('PUSH', at('e', '/inventory/items/8'), at('p', '/promotions'), routePaths)
  rememberScreen('PUSH', at('p', '/promotions'), at('q', '/promotions/latte'), routePaths)
  assert.equal(backTargetFor('q'), -1)
  // 새로고침 뒤처럼 기억이 없으면 위 화면으로, 위 화면도 없으면 홈으로 (바로 전 화면이 앱 화면인지 모른다)
  assert.equal(backTargetFor('unknown'), '/')
  rememberScreen('POP', at('r', '/inventory/items/9'), at('r', '/inventory/items/9'), routePaths)
  assert.equal(backTargetFor('r'), '/inventory')
})

test('뒤로 갔다가 ← 로 앞 칸을 바꾸고 다시 앞으로 오면 바뀐 앞 칸을 본다', () => {
  const at = (key, pathname) => ({ key, pathname })
  // 메뉴 → 품목 상세(b2) → 품목 수정(c2)
  rememberScreen('PUSH', at('m2', '/menu'), at('b2', '/inventory/items/5'), routePaths)
  rememberScreen('PUSH', at('b2', '/inventory/items/5'), at('c2', '/inventory/items/5/edit'), routePaths)
  // 폰 뒤로가기로 품목 상세 → 헤더 ← 가 품목 상세 칸을 재고로 바꾼다 → 폰 앞으로 가기로 품목 수정
  rememberScreen('POP', at('c2', '/inventory/items/5/edit'), at('b2', '/inventory/items/5'), routePaths)
  rememberScreen('REPLACE', at('b2', '/inventory/items/5'), at('i2', '/inventory'), routePaths)
  rememberScreen('POP', at('i2', '/inventory'), at('c2', '/inventory/items/5/edit'), routePaths)
  assert.equal(backTargetFor('c2'), '/inventory/items/5')
})

test('위 화면이 없는 화면을 앱의 첫 기록으로 열었으면 ← 는 홈으로', () => {
  rememberScreen('POP', { key: 'default', pathname: '/suggestions' }, { key: 'default', pathname: '/suggestions' }, routePaths)
  assert.equal(backTargetFor('default'), '/')
})

test('위 화면이 없는 화면은 앱 안에서 왔으면 바로 전 화면으로', () => {
  const at = (key, pathname) => ({ key, pathname })
  rememberScreen('POP', at('h9', '/menu'), at('h9', '/menu'), routePaths)
  rememberScreen('PUSH', at('h9', '/menu'), at('s9', '/settings'), routePaths)
  assert.equal(backTargetFor('s9'), -1)
})

test('쇼핑몰 연결 허락에서 돌아온 뒤 설정의 ← 는 쇼핑몰 화면이 아니라 홈으로', () => {
  const at = (key, pathname) => ({ key, pathname })
  // 쇼핑몰이 콜백 주소로 돌려보내면 앱이 처음부터 열린다 (첫 기록)
  const callback = at('default', '/settings/integrations/malls/coupang/callback')
  rememberScreen('POP', callback, callback, routePaths)
  // 연결을 마치면 콜백 칸을 외부 쇼핑몰 연동으로 바꾼다 → ← 가 그 칸을 설정으로 바꾼다
  rememberScreen('REPLACE', callback, at('m10', '/settings/integrations/malls'), routePaths)
  assert.equal(backTargetFor('m10'), '/settings')
  rememberScreen('REPLACE', at('m10', '/settings/integrations/malls'), at('s10', '/settings'), routePaths)
  assert.equal(backTargetFor('s10'), '/')
})

test('품목 상세에서 발주 제안 상세로 왔으면 앱 안에서 온 것이다 (← 는 품목 상세로)', () => {
  const at = (key, pathname) => ({ key, pathname })
  rememberScreen('POP', at('i11', '/inventory/items/110'), at('i11', '/inventory/items/110'), routePaths)
  rememberScreen('PUSH', at('i11', '/inventory/items/110'), at('d11', '/orders/recommendation/304'), routePaths)
  assert.equal(cameFromApp('d11'), true)
  // 승인하면 상세 칸을 주문 대기로 바꿔 넣는다: 주문 대기도 품목 상세에서 온 것으로 본다
  rememberScreen('REPLACE', at('d11', '/orders/recommendation/304'), at('q11', '/orders/queue'), routePaths)
  assert.equal(cameFromApp('q11'), true)
})

test('알림 · 주소로 발주 제안 상세를 바로 열었으면 앱 안에서 온 것이 아니다 (← 는 발주 제안 목록으로)', () => {
  const opened = { key: 'default', pathname: '/orders/recommendation/304' }
  rememberScreen('POP', opened, opened, routePaths)
  assert.equal(cameFromApp('default'), false)
  assert.equal(cameFromApp('never-seen'), false)
})
