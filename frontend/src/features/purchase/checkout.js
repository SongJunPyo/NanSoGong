/**
 * 주문서 링크를 폰 기본 브라우저(PWA 밖)로 연다 (#457 결정 10: 결제는 쇼핑몰 화면에서 사장님이 직접).
 * 설치한 앱(standalone)에서 새 창으로 열면 기본 브라우저가 열린다. 주소는 http(s) 만 연다.
 */
export function openCheckout(url, open = globalThis.window?.open?.bind(globalThis.window)) {
  if (!/^https?:\/\//i.test(url ?? '')) return false
  open?.(url, '_blank', 'noopener,noreferrer')
  return true
}

/** 주문서 만료 시각 → '오후 3:30까지 결제해 주세요' (만료면 null) */
export function expiresText(expiresAt, now = new Date()) {
  const at = new Date(expiresAt)
  if (Number.isNaN(at.getTime()) || at <= now) return null
  return `${at.toLocaleTimeString('ko-KR', { hour: 'numeric', minute: '2-digit', timeZone: 'Asia/Seoul' })}까지 결제해 주세요`
}
