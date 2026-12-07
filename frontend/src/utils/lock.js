// 잠글 수 있는 화면과 경로 (#526). 서버 LockScreen 값과 같다
export const LOCK_SCREEN_LABELS = { SALES: '매출', SALES_ANALYSIS: '매출 분석', COUPON: '쿠폰 관리' }

/** 경로가 어느 잠금 화면에 속하는지. 매출 분석(/sales/costs) · 쿠폰 관리(/sales/promotions) 외의 /sales 는 매출 */
export function lockedScreen(pathname) {
  if (pathname === '/sales/costs' || pathname.startsWith('/sales/costs/')) return 'SALES_ANALYSIS'
  if (pathname === '/sales/promotions' || pathname.startsWith('/sales/promotions/')) return 'COUPON'
  if (pathname === '/sales' || pathname.startsWith('/sales/')) return 'SALES'
  return null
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
