/**
 * 인터넷 연결 상태 — 브라우저 online · offline 이벤트를 구독한다
 *   useSyncExternalStore(subscribe, getSnapshot) 형태로 쓴다 (OfflineBanner)
 *   target 은 테스트에서 가짜 window 를 넣으려고 받는다
 */
export function createNetworkStatus(target = globalThis.window, navigatorLike = globalThis.navigator) {
  return {
    subscribe(onChange) {
      if (!target) return () => {}
      target.addEventListener('online', onChange)
      target.addEventListener('offline', onChange)
      return () => {
        target.removeEventListener('online', onChange)
        target.removeEventListener('offline', onChange)
      }
    },
    // navigator 가 없으면(서버 렌더 · 테스트) 연결된 것으로 본다
    getSnapshot() {
      return navigatorLike?.onLine ?? true
    },
  }
}

export const networkStatus = createNetworkStatus()
