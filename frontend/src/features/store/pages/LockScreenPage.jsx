import { useState } from 'react'
import { useLocation, useNavigate, useSearchParams } from 'react-router-dom'
import { Lock } from 'lucide-react'
import { Screen } from '@/components/common/layout'
import { Button } from '@/components/common/ui'
import PinPad from '@/components/auth/PinPad'
import { verifyLockPin } from '@/api/lock'
import { useAuthStore } from '@/store/useAuthStore'
import { useLockStore } from '@/store/useLockStore'
import { LOCK_SCREEN_LABELS, lockedScreen, unlockDestination } from '@/utils/lock'

/** 57 잠금 화면: 잠금 비밀번호를 서버에서 확인하고 가려던 화면으로 보낸다 */
export default function LockScreenPage() {
  const [params] = useSearchParams()
  const destination = unlockDestination(params.get('to'))
  const label = LOCK_SCREEN_LABELS[lockedScreen(destination.split(/[?#]/)[0])] ?? '민감 정보'
  const [pin, setPin] = useState('')
  const [busy, setBusy] = useState(false)
  const [error, setError] = useState(null)
  const navigate = useNavigate()
  const { state } = useLocation()

  async function change(next) {
    setPin(next)
    setError(null)
    if (next.length < 6) return
    const epoch = useAuthStore.getState().sessionEpoch
    setBusy(true)
    try {
      await verifyLockPin(next)
      useLockStore.getState().unlock(epoch)
      navigate(destination, { replace: true, state })
    } catch (failure) {
      setError(failure)
      setPin('')
    } finally {
      setBusy(false)
    }
  }

  const mustReset = error?.status === 403 || error?.status === 409
  return (
    <Screen title={label} center>
      <Lock size={40} className="mt-8 text-woori-deep" fill="currentColor" fillOpacity={0.15} />
      <p className="text-center text-[20px] font-bold text-ink whitespace-pre-line">
        {`${label} 정보를 보려면\n잠금 비밀번호를 입력하세요`}
      </p>
      {error && <p role="alert" className="text-center text-label text-danger">{error.message}</p>}
      {mustReset ? (
        <Button to="/settings/lock">잠금 비밀번호 다시 정하기</Button>
      ) : (
        <PinPad value={pin} onChange={change} disabled={busy} />
      )}
    </Screen>
  )
}
