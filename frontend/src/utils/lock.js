// 잠글 수 있는 화면과 경로 (#526). 서버 LockScreen 값과 같다. 하단 탭 단위로 잠근다
import { activeTabForPath } from './navigation.js'

export const LOCK_SCREEN_LABELS = { INVENTORY: '재고', MENU: '메뉴', FINANCE: '금융', COUPON: '쿠폰' }

// 하단 탭(components/common/layout.jsx TABS)과 같은 경로 묶음 + 입고에서 이어지는 정정 요청. 탭 경로를 바꾸면 여기도 바꾼다
const LOCK_TABS = [
  { to: '/inventory', screen: 'INVENTORY', also: ['/orders', '/receiving', '/corrections'] },
  { to: '/menu', screen: 'MENU' },
  { to: '/finance', screen: 'FINANCE', also: ['/sales'] },
  { to: '/benefits', screen: 'COUPON', also: ['/promotions', '/sales/promotions'] },
]

/** 경로가 어느 잠금 화면(탭)에 속하는지. 겹치면 더 긴 경로가 이긴다 (/sales/promotions 는 쿠폰) */
export function lockedScreen(pathname) {
  return activeTabForPath(LOCK_TABS, pathname)?.screen ?? null
}

/** 간편 로그인 기기 목록의 날짜 (한국 시간, 2026.12.07). 없으면 null */
export function formatLockDeviceDate(instant) {
  const date = instant ? new Date(instant) : null
  if (!date || Number.isNaN(date.getTime())) return null
  const parts = Object.fromEntries(new Intl.DateTimeFormat('en-CA', { timeZone: 'Asia/Seoul', year: 'numeric', month: '2-digit', day: '2-digit' })
    .formatToParts(date).map(({ type, value }) => [type, value]))
  return `${parts.year}.${parts.month}.${parts.day}`
}

/** 잠금을 푼 뒤 돌아갈 곳. 다른 사이트로 나가는 주소는 받지 않는다 */
export function unlockDestination(to) {
  return typeof to === 'string' && to.startsWith('/') && !to.startsWith('//') && lockedScreen(to.split(/[?#]/)[0]) ? to : '/'
}
