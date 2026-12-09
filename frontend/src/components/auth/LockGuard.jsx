import { Navigate, useLocation } from 'react-router-dom'
import { useAuthStore } from '@/store/useAuthStore'
import { useLockStore } from '@/store/useLockStore'
import { useLockSettings } from '@/hooks/useLockSettings'
import { lockedScreen } from '@/utils/lock'
import SessionLoading from './SessionLoading'

/** 잠근 탭(재고 · 메뉴 · 금융 · 쿠폰)에 들어가면 잠금 화면으로 보낸다. 한 번 풀면 이번 로그인 동안 열린다 (#526) */
export default function LockGuard({ children }) {
  const { pathname, search, hash, state } = useLocation()
  const screen = lockedScreen(pathname)
  const epoch = useAuthStore((state) => state.sessionEpoch)
  const unlocked = useLockStore((state) => state.unlockedEpoch === epoch)
  const settings = useLockSettings({ enabled: Boolean(screen) && !unlocked })
  if (!screen || unlocked) return children
  if (settings.isPending) return <SessionLoading />
  // 설정을 못 읽었다고 잠긴 화면을 그냥 열지 않는다
  if (settings.error) return <main className="p-6"><p role="alert" className="text-label text-danger">{settings.error.message}</p><button type="button" onClick={() => settings.refetch()} className="min-h-11 text-label font-bold text-woori-deep">다시 확인하기</button></main>
  if (!settings.data.enabled || !settings.data.screens.includes(screen)) return children
  return <Navigate to={`/lock?to=${encodeURIComponent(pathname + search + hash)}`} state={state} replace />
}
