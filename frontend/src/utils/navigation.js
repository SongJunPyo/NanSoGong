import { matchRoutes } from 'react-router-dom'

// 주소 모양으로는 위 화면을 알 수 없는 화면
const PARENT_OVERRIDES = {
  '/inventory/adjust/discard': '/inventory', // 실사(/inventory/adjust)와 같은 '재고 조정' 화면의 칩 탭
  '/orders/checkout': '/orders/queue',
  '/receiving': '/orders',
  '/corrections/new': '/receiving',
  '/corrections/:id': '/receiving', // 정정 요청을 마친 뒤 ← 가 작성 화면으로 돌아가지 않게
  '/promotions/coupons/:id': '/benefits/performance',
  '/settings/integrations/malls': '/settings', // 주소는 POS 연동(/settings/integrations) 아래지만 설정의 같은 층 메뉴
}
// 같은 화면을 여는 두 주소: 하단 탭이 쓰는 주소로 맞춘다
const SAME_SCREEN = { '/sales': '/finance', '/promotions': '/benefits' }

/**
 * 화면 구조상 한 단계 위 화면의 주소 (품목 수정 → 품목 상세 → 재고). 없으면 undefined
 *   실제 주소가 아니라 화면 경로 모양(routePaths)을 앞에서부터 잘라 찾는다.
 *   실제 주소를 자르면 /promotions/coupons/7 → /promotions/coupons 가 '/promotions/:id' 에 맞아 틀린 화면이 된다
 */
export function parentPath(pathname, routePaths) {
  const route = matchRoutes(routePaths.map((path) => ({ path })), pathname)?.[0]?.route.path
  if (!route) return undefined
  if (PARENT_OVERRIDES[route]) return PARENT_OVERRIDES[route]
  const pattern = route.split('/')
  for (let n = pattern.length - 1; n > 1; n--) {
    const parent = pathname.split('/').slice(0, n).join('/')
    // 새로 만드는 중(/inventory/items/new/edit)이면 아직 상세 화면이 없다
    if (routePaths.includes(pattern.slice(0, n).join('/')) && !parent.endsWith('/new')) {
      return SAME_SCREEN[parent] ?? parent
    }
  }
}

// 방문 기록 칸(location.key)마다: 주소 · 위 화면 · 바로 앞 칸의 key. 새로고침하면 비며, 그때는 위 화면으로 바꿔 간다
const backByKey = new Map()

/** 화면을 옮길 때마다 AppRouter 가 부른다 */
export function rememberScreen(type, from, to, routePaths) {
  const before = type === 'PUSH' ? from.key
    : type === 'REPLACE' ? backByKey.get(from.key)?.before
      : backByKey.get(to.key)?.before
  // 바꿔 넣은 칸을 앞 칸으로 기억하던 뒤쪽 칸(앞으로 가기로 갈 수 있는 칸)도 새 칸을 보게 한다
  if (type === 'REPLACE') for (const screen of backByKey.values()) if (screen.before === from.key) screen.before = to.key
  backByKey.set(to.key, { pathname: to.pathname, parent: parentPath(to.pathname, routePaths), before })
}

/**
 * 헤더 ← 가 갈 곳. 위 화면이 바로 앞 기록이면 -1 (기록을 되돌려 스크롤 · 필터를 살린다), 아니면 위 화면 주소.
 * 위 화면이 없는 화면(첫 단계 화면 · 가입 흐름)은 -1 (바로 전 화면). 바로 전 화면이 앱 화면인지 모르면 홈으로:
 *   앱의 첫 기록(알림 · 주소로 바로 연 화면), 새로고침 뒤, 외부 사이트(쇼핑몰 연결 허락)에서 돌아온 뒤.
 *   이때 기록을 되돌리면 앱 밖(쇼핑몰 화면)으로 나간다
 */
export function backTargetFor(key) {
  const { parent, before } = backByKey.get(key) ?? {}
  if (!parent) return cameFromApp(key) ? -1 : '/'
  const previous = backByKey.get(before)?.pathname
  return parent === (SAME_SCREEN[previous] ?? previous) ? -1 : parent
}

/** 바로 앞 기록 칸이 기억에 있는 앱 화면인지. 아니면(앱의 첫 기록 · 새로고침 뒤 · 외부 사이트에서 돌아온 뒤) 기록을 되돌리면 앱 밖으로 나갈 수 있다 */
export function cameFromApp(key) {
  return backByKey.has(backByKey.get(key)?.before)
}

/** '/'는 정확히 일치하고, 다른 탭과 별칭은 경로 구간 단위로 하위 화면까지 포함한다. */
export function tabMatchesPath(tab, pathname) {
  return [tab.to, ...(tab.also ?? [])].some((path) =>
    pathname === path || (path !== '/' && pathname.startsWith(`${path}/`)))
}

/** 별칭이 겹치면 더 구체적인 경로의 탭 하나만 선택한다. */
export function activeTabForPath(tabs, pathname) {
  let active
  let longest = -1
  for (const tab of tabs) {
    for (const path of [tab.to, ...(tab.also ?? [])]) {
      if (path.length > longest && tabMatchesPath({ to: path }, pathname)) {
        active = tab
        longest = path.length
      }
    }
  }
  return active
}
