import { useSyncExternalStore } from 'react'
import { CloudOff } from 'lucide-react'
import { networkStatus } from '@/lib/network-status'

/**
 * 인터넷이 끊기면 화면 맨 위에 띄우는 안내 띠 — AppRouter 에 한 번만 둔다
 *   홈 화면 앱(PWA)은 끊겨도 저장된 화면 틀만 떠서 아무 안내가 없었다 (#551)
 *   다시 연결되면 띠만 지운다. 멈춰 있던 요청은 TanStack Query 가 연결이 돌아오면 다시 보낸다
 */
export function OfflineBanner() {
  const online = useSyncExternalStore(networkStatus.subscribe, networkStatus.getSnapshot, () => true)
  if (online) return null

  return (
    <div className="pointer-events-none fixed inset-x-0 top-0 z-[80] flex justify-center px-3 pt-[calc(8px+env(safe-area-inset-top))]">
      <p
        role="alert"
        className="flex max-w-md items-center gap-3 rounded-2xl bg-ink px-4 py-2.5 text-white shadow-lg"
      >
        <CloudOff size={20} aria-hidden="true" className="shrink-0" />
        <span className="flex flex-col">
          <span className="text-label font-bold">인터넷 연결이 끊겼어요</span>
          <span className="text-caption text-white/80">연결되면 다시 불러올게요</span>
        </span>
      </p>
    </div>
  )
}
