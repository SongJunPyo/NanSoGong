// 잠글 수 있는 화면과 경로 (#526). 서버 LockScreen 값과 같다
export const LOCK_SCREEN_LABELS = { SALES: '매출', SALES_ANALYSIS: '매출 분석', COUPON: '쿠폰 관리' }

/** 경로가 어느 잠금 화면에 속하는지. 매출 분석(/sales/costs) · 쿠폰 관리(/sales/promotions) 외의 /sales 는 매출 */
export function lockedScreen(pathname) {
  if (pathname === '/sales/costs' || pathname.startsWith('/sales/costs/')) return 'SALES_ANALYSIS'
  if (pathname === '/sales/promotions' || pathname.startsWith('/sales/promotions/')) return 'COUPON'
  if (pathname === '/sales' || pathname.startsWith('/sales/')) return 'SALES'
  return null
}

/** 잠금을 푼 뒤 돌아갈 곳. 다른 사이트로 나가는 주소는 받지 않는다 */
export function unlockDestination(to) {
  return typeof to === 'string' && to.startsWith('/') && !to.startsWith('//') && lockedScreen(to.split(/[?#]/)[0]) ? to : '/'
}
