import { useLayoutEffect, useSyncExternalStore } from 'react'
import { CloudOff } from 'lucide-react'
import { networkStatus } from '@/lib/network-status'

/**
 * 인터넷이 끊기면 화면 맨 위에 띄우는 한 줄 안내 띠 — AppRouter 에 한 번만 둔다
 *   홈 화면 앱(PWA)은 끊겨도 저장된 화면 틀만 떠서 아무 안내가 없었다 (#551)
 *   끊긴 동안 <html data-offline> 을 달아 화면 틀을 띠 높이(--offline-banner-height)만큼 내린다 — 헤더를 가리지 않게
 *   다시 연결되면 띠만 지운다. 멈춰 있던 요청은 TanStack Query 가 연결이 돌아오면 다시 보낸다
 */
export function OfflineBanner() {
  const online = useSyncExternalStore(networkStatus.subscribe, networkStatus.getSnapshot, () => true)

  useLayoutEffect(() => {
    document.documentElement.toggleAttribute('data-offline', !online)
    return () => document.documentElement.removeAttribute('data-offline')
  }, [online])

  if (online) return null

  return (
    <p
      role="alert"
      className="fixed inset-x-0 top-0 z-[80] flex h-[var(--offline-banner-height)] items-center justify-center gap-1.5 bg-ink px-3 pt-[env(safe-area-inset-top)] text-caption whitespace-nowrap text-white"
    >
      <CloudOff size={16} aria-hidden="true" className="shrink-0" />
      <span className="font-bold">인터넷 연결이 끊겼어요</span>
      <span className="truncate text-white/80">· 연결되면 다시 불러올게요</span>
    </p>
  )
}
