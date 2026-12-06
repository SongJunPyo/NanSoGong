import { useSyncExternalStore } from 'react'

const HOVER_QUERY = '(hover: hover) and (pointer: fine)'

const subscribeTo = (query) => (onChange) => {
  const media = window.matchMedia(query)
  media.addEventListener('change', onChange)
  return () => media.removeEventListener('change', onChange)
}
const subscribeHover = subscribeTo(HOVER_QUERY)

/** 창 크기와 관계없이 모바일 화면을 사용한다. */
export function useIsDesktop() {
  return false
}

/** 마우스를 올릴 수 있는 기기인지 (툴팁을 hover 로 열지, 눌러서 열지) */
export function useCanHover() {
  return useSyncExternalStore(subscribeHover, () => window.matchMedia(HOVER_QUERY).matches, () => false)
}
